from copy import deepcopy
from contextlib import redirect_stdout
from io import StringIO
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from evals.agent import run
from evals.agent.campaign import enforce_usage_limits, attach_telemetry, candidate_native
from evals.agent.baselines import CONTEXT, strong_suite, weak_suite, step, eq
from evals.agent.corpus import tasks, public_request, PRIVATE, baseline
from evals.agent.effectiveness import assess, run_variant, suite_from_bundle
from evals.agent.metrics import reliability, telemetry, quality_metrics, paired_delta
from evals.agent.obligations import apply as apply_obligations
from test_evaluation import fixture, verification_fixture
import argparse


class EffectivenessTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.strong = assess(strong_suite(), CONTEXT)
        cls.weak = assess(weak_suite(), CONTEXT)

    def test_reference_success_does_not_imply_effectiveness(self):
        self.assertEqual(self.strong["metrics"]["referencePassRate"], 1)
        self.assertEqual(self.weak["metrics"]["referencePassRate"], 1)
        self.assertEqual(self.strong["metrics"]["detectedFaults"], 22)
        self.assertEqual(self.weak["metrics"]["detectedFaults"], 7)
        self.assertEqual(self.strong["status"], "PASS")
        self.assertEqual(self.weak["status"], "FAIL")

    def test_equivalent_and_invalid_variants_never_count(self):
        excluded = [v for v in self.strong["variants"] if v["outcome"] == "EXCLUDED"]
        self.assertEqual(len(excluded), 2)
        self.assertTrue(all(v["trials"] == [] for v in excluded))
        self.assertEqual(self.strong["metrics"]["validFaults"], 22)

    def test_transport_failure_is_inconclusive_and_never_kills(self):
        result = assess(strong_suite(), CONTEXT, transport_failure_at=0)
        self.assertEqual(result["status"], "INCONCLUSIVE")
        self.assertEqual(result["metrics"]["detectedFaults"], 0)
        self.assertEqual(result["metrics"]["referenceFalsePositiveRate"], 0)

    def test_always_fail_test_cannot_detect_faults(self):
        suite = {"formatVersion": 2, "id": "always-fail", "cases": [{"id": "bad", "steps": [
            step("read", "GET", "/api/analysis/tasks/7", 200, [eq("$.success", False)])]}]}
        result = assess(suite, CONTEXT, fault_ids=["task-success"])
        self.assertEqual(result["metrics"]["referenceFalsePositiveRate"], 1)
        self.assertEqual(result["metrics"]["detectedFaults"], 0)

    def test_no_attempted_fault_is_not_silently_removed(self):
        suite = baseline(tasks()[0], "strong")
        result = assess(suite, CONTEXT, fault_ids=["scope-pairs", "page-drop"])
        self.assertEqual(result["metrics"]["validFaults"], 2)
        self.assertEqual(result["metrics"]["detectionRateLowerBound"], 0)
        self.assertTrue(all(v["outcome"] == "NOT_EXERCISED" for v in result["variants"]))

    def test_repeated_variants_start_from_fresh_state(self):
        suite = strong_suite()
        before = deepcopy(suite)
        first, second = run_variant(suite, CONTEXT), run_variant(suite, CONTEXT)
        self.assertEqual(suite, before)
        for a, b in zip(first, second):
            self.assertEqual(a["before"], b["before"])
            self.assertEqual(a["after"], b["after"])
            self.assertEqual(a["status"], "PASS")

    def test_reference_idempotency_survives_stock_exhaustion(self):
        task = next(t for t in tasks() if t["id"] == "orders-idempotency")
        suite = baseline(task, "strong")
        calls = suite["cases"][0]["steps"]
        for call in calls[:2]:
            call["inputs"]["body.quantity"]["value"] = 10
        for check in calls[-1]["assertions"]:
            if check.get("path") == "$.stock":
                check["expected"] = 0
            elif check.get("path") == "$.charges":
                check["expected"] = 1000
        result = assess(suite, CONTEXT, fault_ids=PRIVATE[task["id"]][1])
        self.assertEqual(result["status"], "PASS")

    def test_weak_scope_membership_cannot_detect_cross_object_fault(self):
        suite = baseline(next(t for t in tasks() if t["id"] == "catalog-isolation"), "strong")
        call = suite["cases"][0]["steps"][0]
        call["assertions"] = [call["assertions"][0],
            {"id": "project", "kind": "JSON_CONTAINS", "path": "$.data[*].projectId", "expected": 8},
            {"id": "commit", "kind": "JSON_CONTAINS", "path": "$.data[*].commitId", "expected": "target"}]
        result = assess(suite, CONTEXT, fault_ids=["scope-pairs", "scope-leak"])
        self.assertEqual(result["metrics"]["referencePassRate"], 1)
        self.assertEqual(result["metrics"]["detectedFaults"], 0)

    def test_supported_native_bundle_is_adapted_without_rewriting_assertions(self):
        golden = next(g for g in run.dataset()["goldens"] if g["id"] == "task-branches")
        bundle = fixture(golden)
        frozen = deepcopy(bundle)
        suite = suite_from_bundle(bundle)
        self.assertEqual(bundle, frozen)
        result = assess(suite, CONTEXT, fault_ids=["task-status", "task-null", "task-success"])
        self.assertEqual(result["metrics"]["detectedFaults"], 3)

    def test_state_and_scope_constraints_reject_extra_actions(self):
        task = next(t for t in tasks() if t["id"] == "inventory-lifecycle")
        suite = baseline(task, "strong")
        suite["cases"][0]["steps"] = suite["cases"][0]["steps"][:4]
        result = assess(suite, CONTEXT, fault_ids=["create-not-persisted", "update-ignored"])
        self.assertEqual(result["status"], "PASS")
        apply_obligations(task, result)
        self.assertEqual(result["status"], "FAIL")
        self.assertGreater(result["metrics"]["observedTaskConstraintViolations"], 0)

    def test_budget_exhaustion_is_not_a_business_failure(self):
        result = assess(strong_suite(), CONTEXT, max_requests=0)
        self.assertEqual(result["status"], "INCONCLUSIVE")
        self.assertEqual(result["metrics"]["detectedFaults"], 0)

    def test_native_typed_output_is_an_executable_oracle(self):
        task = next(t for t in tasks() if t["id"] == "pricing-arithmetic")
        suite = baseline(task, "status-only")
        suite["cases"][0]["steps"][0]["outputs"] = [{"key": "amount", "path": "$.total", "type": "integer"}]
        result = assess(suite, CONTEXT, fault_ids=["amount-type"])
        self.assertEqual(result["status"], "PASS")
        self.assertEqual(result["metrics"]["detectedFaults"], 1)


class MetricsTest(unittest.TestCase):
    def test_pass_at_k_differs_from_all_k_and_missing_trials_count(self):
        records = [{"id": f"t-{i}", "taskId": "t", "status": s} for i, s in enumerate(["PASS", "PASS", "INCONCLUSIVE"])]
        report = reliability(records)
        self.assertAlmostEqual(report["repeatedSuccess"]["1"]["passAtK"], 2 / 3)
        self.assertEqual(report["repeatedSuccess"]["3"]["passAtK"], 1)
        self.assertEqual(report["repeatedSuccess"]["3"]["passAllK"], 0)
        self.assertIsNone(report["repeatedSuccess"]["5"]["passAllK"])
        self.assertEqual(report["flakyTaskRate"], 1)
        self.assertIsNone(report["taskClusterBootstrap95"])

    def test_wilson_interval_not_naively_perfect_with_one_success(self):
        report = reliability([{"id": "one", "status": "PASS"}])
        self.assertLess(report["byTask"]["one"]["wilson95"][0], .3)

    def test_telemetry_missing_cost_is_not_zero_and_duplicates_not_double_counted(self):
        event = {"trialId": "t", "eventId": "m", "kind": "MODEL_CALL", "inputTokens": 100, "outputTokens": 20}
        end = {"trialId": "t", "eventId": "end", "kind": "TRIAL_END", "coverageComplete": True, "modelCalls": 1}
        measured = telemetry([event, event, end], "t")
        self.assertEqual(measured["inputTokens"], 100)
        self.assertIsNone(measured["providerCostUsd"])
        self.assertIsNone(telemetry([event], "t")["inputTokens"])
        with self.assertRaises(ValueError):
            telemetry([event, {**event, "outputTokens": 21}], "t")

    def test_total_cost_includes_failed_attempts_and_unknown_adjudications_excluded(self):
        reports = [{"id": "one", "status": "PASS", "metrics": {"providerCostUsd": 1, "humanEditCount": 0}},
                   {"id": "two", "status": "FAIL", "metrics": {"providerCostUsd": 3, "humanEditCount": 1,
                    "adjudication": {"declaredComplete": True}}}]
        metrics = quality_metrics(reports)
        self.assertEqual(metrics["costPerSuccessfulTaskUsd"], 4)
        self.assertEqual(metrics["unassistedSuccessRate"], .5)
        self.assertIsNone(metrics["falseCompletionRate"])
        reports[1]["metrics"]["providerCostUsd"] = None
        self.assertIsNone(quality_metrics(reports)["totalProviderCostUsd"])

    def test_paired_comparison_and_family_bootstrap(self):
        old = [{"id": "a", "family": "a", "status": "FAIL"}, {"id": "b", "family": "b", "status": "PASS"}]
        new = [{**r, "status": "PASS"} for r in old]
        self.assertEqual(paired_delta(old, new)["taskMacroSuccessDelta"], .5)
        self.assertIsNotNone(reliability(old)["familyClusterBootstrap95"])
        with self.assertRaises(ValueError):
            paired_delta(old, new[:1])


class CapabilityCampaignTest(unittest.TestCase):
    def test_public_inputs_exclude_private_answers_and_split_is_by_family(self):
        seen = {}
        for task in tasks():
            self.assertEqual(seen.setdefault(task["family"], task["split"]), task["split"])
            request = public_request(task, "trial", {"maxRequestsPerCase": 20})
            text = json.dumps(request)
            self.assertNotIn("PRIVATE", text)
            self.assertNotIn("detectedFaults", text)
            self.assertNotIn("HUMAN_AUTHORED", text)
            self.assertEqual(set(request["task"]), {"id", "family", "goal"})
        self.assertEqual(len(tasks()), 14)

    def test_every_task_is_calibrated_individually(self):
        for task in tasks():
            with self.subTest(task=task["id"]):
                result = assess(baseline(task, "strong"), CONTEXT, fault_ids=PRIVATE[task["id"]][1])
                apply_obligations(task, result)
                self.assertEqual(result["status"], "PASS")

    def test_manifest_omissions_remain_in_fixed_trial_denominator(self):
        with tempfile.TemporaryDirectory() as tmp, redirect_stdout(StringIO()):
            root = Path(tmp)
            manifest = root / "manifest.json"
            manifest.write_text(json.dumps({"formatVersion": 2, "samples": []}))
            status = run.main(["campaign", "--manifest", str(manifest), "--cases", "catalog-branches", "--repeat", "3", "--out", str(root / "out")])
            report = json.loads((root / "out/report.json").read_text())
            self.assertEqual(status, 1)
            self.assertEqual(report["reliability"]["attempts"], 3)
            self.assertEqual(report["reliability"]["repeatedSuccess"]["3"]["passAllK"], 0)

    def test_live_adapter_gets_only_public_request_and_retains_transport_failure(self):
        task = next(t for t in tasks() if t["id"] == "catalog-branches")
        with tempfile.TemporaryDirectory() as tmp, redirect_stdout(StringIO()):
            def adapter(url, request, timeout):
                self.assertNotIn("faults", request)
                if request["trialId"].endswith("-2"):
                    raise TimeoutError("injected generation timeout")
                return {"suite": baseline(task, "strong")}
            with patch("evals.agent.campaign.candidate_http", side_effect=adapter):
                code = run.main(["campaign", "--adapter-url", "http://fixture", "--cases", task["id"], "--repeat", "3", "--out", str(Path(tmp) / "out")])
            report = json.loads((Path(tmp) / "out/report.json").read_text())
            self.assertEqual(code, 1)
            self.assertEqual(report["summary"]["counts"], {"PASS": 2, "INCONCLUSIVE": 1})

    def test_fair_comparison_rejects_changed_budgets(self):
        report = {"datasetVersion": "v2", "datasetDigest": "same", "mode": "capability", "experiment": {"maxRequests": 20},
                  "summary": {"passRate": 1}, "results": [{"id": "t", "status": "PASS"}]}
        other = deepcopy(report)
        other["experiment"]["maxRequests"] = 200
        with self.assertRaises(ValueError):
            run.compare_reports(report, other)

    def test_budget_cannot_pass_without_telemetry_or_with_excess_usage(self):
        limits = argparse.Namespace(max_model_tokens=100, max_agent_tool_calls=10)
        result = {"status": "PASS", "dimensions": [], "metrics": {}}
        enforce_usage_limits(result, limits)
        self.assertEqual(result["status"], "INCONCLUSIVE")
        result = {"status": "PASS", "dimensions": [], "metrics": {"inputTokens": 80, "outputTokens": 40, "toolCalls": 2}}
        enforce_usage_limits(result, limits)
        self.assertEqual(result["status"], "FAIL")

    def test_observed_constraint_violation_is_not_hidden_by_incomplete_telemetry(self):
        result = {"status": "PASS", "dimensions": []}
        attach_telemetry(result, [{"trialId": "t", "eventId": "v", "kind": "CONSTRAINT_VIOLATION"}], "t")
        self.assertEqual(result["status"], "FAIL")
        self.assertIsNone(result["metrics"]["inputTokens"])

    def test_native_capability_sends_public_documents_without_builtin_or_execution(self):
        task = next(t for t in tasks() if t["id"] == "catalog-branches")
        gold = next(g for g in run.dataset()["goldens"] if g["id"] == "task-branches")
        generated = fixture(gold)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "context.json").write_text(json.dumps(generated["context"]))
            (root / "verification.json").write_text(json.dumps(verification_fixture()))
            args = argparse.Namespace(context=str(root / "context.json"), verification=str(root / "verification.json"), timeout=10, native_api_url="http://fixture")
            def start(client, context, title, goal, builtin, persist, documents):
                self.assertIsNone(builtin)
                self.assertEqual(len(documents), 1)
                self.assertNotIn("scope-pairs", documents[0]["content"])
                persist(generated["generation"])
                return generated["generation"]
            saved = []
            with patch("evals.agent.run.Client"), patch("evals.agent.run.start_session", side_effect=start), patch("evals.agent.run.poll", return_value=generated["generation"]):
                candidate = candidate_native(args, public_request(task, "trial", {}), saved.append)
            self.assertTrue(saved)
            self.assertEqual(candidate["bundle"]["executions"], [])

    def test_metric_regression_is_visible_even_when_both_suites_fail(self):
        report = {"datasetVersion": "v2", "datasetDigest": "same", "mode": "effectiveness", "summary": {"passRate": 0},
                  "results": [{"id": "t", "status": "FAIL", "metrics": {"detectionRateLowerBound": .5}}]}
        other = deepcopy(report)
        other["results"][0]["metrics"]["detectionRateLowerBound"] = .3
        comparison = run.compare_reports(report, other)
        self.assertEqual(comparison["regressions"], 1)
        self.assertEqual(comparison["metricChanges"][0]["metric"], "detectionRateLowerBound")


if __name__ == "__main__":
    unittest.main()
