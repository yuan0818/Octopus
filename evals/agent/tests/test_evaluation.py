"""Adversarial scorer checks and native API contract tests; no live model or shared DB."""
import argparse
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from evals.agent import run
from evals.agent.scoring import (canonical, check_key, coverage, digest, percentile,
                                score_bundle as production_score_bundle, summarize)



from functools import lru_cache
import atexit
import subprocess
from evals.agent.oracles import native_json, evaluate

SOURCE_TEXT = {
    "AnalysisController.java": "getTaskStatus Result.success(analysisTaskService.getTaskDetails(taskId))",
    "AnalysisTaskService.java": "getTask(Long taskId) orElseThrow(() -> new ResourceNotFoundException",
    "GlobalExceptionHandler.java": "HttpStatus.NOT_FOUND Result.error(404",
    "QueryController.java": "getEndpoints queryService.getEndpoints(projectId, branch, commitId)",
}

def source_text(name):
    return '// synthetic evaluation evidence\n// ' + SOURCE_TEXT[name]

@lru_cache(maxsize=1)
def source_fixture():
    temp = tempfile.TemporaryDirectory()
    atexit.register(temp.cleanup)
    root = Path(temp.name)
    for name in ('AnalysisController.java', 'AnalysisTaskService.java', 'GlobalExceptionHandler.java', 'QueryController.java'):
        file = root / 'api' / name
        file.parent.mkdir(exist_ok=True)
        file.write_text(source_text(name) + '\n')
    for command in (["init", "-b", "main"], ["add", "."], ["-c", "user.name=Eval", "-c", "user.email=eval@example.invalid", "commit", "-m", "fixture"]):
        subprocess.run(["git", "-C", str(root), *command], check=True, capture_output=True)
    commit = subprocess.check_output(["git", "-C", str(root), "rev-parse", "HEAD"], text=True).strip()
    return root, commit


def verification_fixture():
    root, commit = source_fixture()
    return {"sourceRoot": str(root), "runtimeContext": {"analysisTaskId": 7, "projectId": 8, "branch": "main", "commitId": commit}, "serviceOrigins": ["http://fixture:8001"]}


def score_bundle(bundle, golden, require_execution=False):
    return production_score_bundle(bundle, golden, require_execution, verification_fixture())

def fixture(golden):
    """Synthetic native wire format. Not recorded as model performance evidence."""
    context = {"repository": {"repositoryKey": "fixture", "modulePaths": ["api"], "branch": "main", "commitId": source_fixture()[1]},
               "model": "scripted-fixture", "environment": "isolated-fixture"}
    sources = [{"id": f"source{i}", "filePath": "api/" + file, "lineStart": 1, "lineEnd": 2,
                "kind": "SOURCE_LINES", "commitId": source_fixture()[1], "text": source_text(file)}
               for i, file in enumerate(golden["requiredSourceFiles"])]
    source_ids = [s["id"] for s in sources]
    drafts, items = [], []
    for case_index, case in enumerate(golden["cases"]):
        nodes, design_calls, assertions, operations, provenance = [], [], {}, [], {}
        for index, call in enumerate(case["calls"]):
            call_id, op_id = f"call{index}", f"op{case_index}_{index}"
            ref = op_id + "@v1"
            checks = [{"id": f"check{i}", **deepcopy(check)} for i, check in enumerate(call["checks"])]
            nodes.append({"id": call_id, "operationRef": ref, "inputs": deepcopy(call["inputs"]), "outputs": [], "states": [], "waitMillis": 0})
            assertions[call_id] = [{"id": "status", "kind": "STATUS_EQUALS", "path": None, "expected": call["status"]}, *checks]
            provenance.update({call_id + "/" + a["id"]: {"type": "CODE", "ref": "source/" + source_ids[0]} for a in assertions[call_id]})
            design_calls.append({"id": call_id, "operationRef": ref, "expectedStatus": call["status"],
                                 "inputs": [{"port": p, "source": b["source"], "valueJson": canonical(b["value"])} for p, b in call["inputs"].items()],
                                 "outputs": [], "evidenceIds": source_ids,
                                 "checks": [{"id": c["id"], "kind": c["kind"], "path": c["path"], "expectedJson": canonical(c["expected"])} for c in checks]})
            operations.append({"operationId": op_id, "revision": "v1", "method": call["method"], "path": call["path"],
                               "implementations": [{"projectId": 1, "branch": "main", "commitId": source_fixture()[1]}],
                               "responseSchema": {str(call["status"]): {"type": "object"}}})
        point = {"id": "point", "covers": [n["id"] for n in nodes], "assertions": assertions, "inputOverrides": {},
                 "generatedFrom": {"design": {"designItemId": case["id"]}, "expectationSources": provenance}}
        flow = {"flowId": "flow" + str(case_index), "revision": 1, "nodes": nodes,
                "initialContext": {}, "stateModels": [], "dependencies": [], "steps": [{"id": n["id"], "mode": "SERIAL", "calls": [deepcopy(n)], "assertions": []} for n in nodes], "testPoints": [point]}
        drafts.append({"flow": flow, "operations": operations})
        items.append({"id": case["id"], "evidenceIds": source_ids, "execution": {"calls": design_calls}, "gaps": []})
    design = {"scope": context["repository"], "testItems": items, "sources": sources, "reads": [], "pendingExploration": []}
    turn = {"id": "turn", "state": "READY", "context": context, "drafts": drafts,
            "tasks": [{"id": "design", "plan": {"action": "DESIGN_CASES"}}],
            "delivery": {"state": "COMPLETE", "executed": False, "total": len(items), "reviewable": len(items)}}
    session = {"id": "generation", "revision": 1, "context": context, "turns": [turn], "drafts": drafts,
               "artifacts": [{"id": "design", "kind": "CASES", "data": design}]}
    return {"formatVersion": 1, "caseId": golden["id"], "context": context, "generation": session, "executions": []}


def add_execution(bundle):
    for index, draft in enumerate(bundle["generation"]["drafts"]):
        flow = draft["flow"]
        point = flow["testPoints"][0]
        ir = {"flowHash": digest(flow), "flowId": flow["flowId"], "flowRevision": flow["revision"], "testPointId": point["id"],
              "initialContext": {}, "stateModels": [], "dependencies": [], "intentionallyViolatedRule": None,
              "operations": draft["operations"],
              "executionSteps": [{"id": g["id"], "mode": g["mode"], "callIds": [n["id"] for n in g["calls"]], "assertions": []} for g in flow["steps"]],
              "steps": [{**deepcopy(node), "assertions": point["assertions"][node["id"]]} for node in flow["nodes"]]}
        context = verification_fixture()["runtimeContext"]
        samples = []
        for node, operation in zip(flow["nodes"], draft["operations"]):
            assertions = point["assertions"][node["id"]]
            status = next(a["expected"] for a in assertions if a["kind"] == "STATUS_EQUALS")
            body = {}
            for a in assertions:
                if a["kind"] == "STATUS_EQUALS":
                    continue
                value = context[a["expected"]["key"]] if a["kind"].endswith("_CONTEXT") else a["expected"]
                path = a["path"].replace("$.body", "$")[2:]
                if "[*]" in path:
                    container, field = path.split("[*].")
                    body.setdefault(container, [{}])[0][field] = value
                elif "." in path:
                    container, field = path.split(".", 1)
                    body.setdefault(container, {})[field] = value
                else:
                    body[path] = value
            path = operation["path"]
            query = {}
            for key, binding in node["inputs"].items():
                value = context[binding["value"]] if binding["source"] == "context" else binding["value"]
                if key.startswith("path."):
                    path = path.replace("{" + key[5:] + "}", str(value))
                elif key.startswith("query."):
                    query[key[6:]] = value
            from urllib.parse import urlencode
            checks = []
            for a in assertions:
                check = {**deepcopy(a), **evaluate(a, body, status, context)}
                if a["kind"] == "STATUS_EQUALS":
                    check["actual"] = str(check["actual"])
                checks.append(check)
            samples.append({"label": "step:" + node["id"], "checks": checks,
                            "request": {"method": operation["method"], "url": "http://fixture:8001" + path + ("?" + urlencode(query) if query else "")},
                            "response": {"captureStatus": "CAPTURED", "body": canonical(body), "status": str(status)}})
        report = {"executionComplete": True, "gatePassed": True, "verdict": "PASS",
                  "calls": [{"callId": call, "dispatch": "DISPATCHED", "response": "RECEIVED", "assertions": "PASS"} for call in point["covers"]],
                  "samples": samples}

        record = {"id": f"run{index}", "scenarioId": f"scenario{index}", "state": "COMPLETED", "verdict": "PASS", "reportJson": canonical(report)}
        session = {"id": "execution", "turns": [{"id": "run-turn", "state": "READY", "tasks": [
            {"id": "execute", "plan": {"action": "RUN_SCENARIO"}}, {"id": "observe", "plan": {"action": "OBSERVE_RUN"}}]}],
            "artifacts": [{"id": "execute", "kind": "RUN", "data": {"runId": record["id"]}},
                          {"id": "observe", "kind": "OBSERVATION", "data": {"runId": record["id"], "verdict": "PASS", "executionComplete": True}}]}
        bundle["executions"].append({"flowId": flow["flowId"], "testPointId": point["id"],
                                     "confirmedFlow": {"definition": deepcopy(flow), "hash": digest(flow), "status": "CONFIRMED"},
                                     "scenario": {"id": record["scenarioId"], "flowId": flow["flowId"], "flowRevision": 1, "testPointId": point["id"], "irJson": canonical(ir)},
                                     "run": record, "session": session})
        session["context"] = {**bundle["context"], "flowId": flow["flowId"], "flowRevision": 1, "testPointId": point["id"], "scenarioId": record["scenarioId"]}
        bundle["executions"][-1]["scenario"]["irHash"] = __import__("hashlib").sha256(canonical(ir).encode()).hexdigest()


class ScoringTest(unittest.TestCase):
    def setUp(self):
        self.data = run.dataset()
        self.gold = self.data["goldens"][0]
        self.bundle = fixture(self.gold)

    def score(self, execute=False):
        return score_bundle(self.bundle, self.gold, execute)

    def dimension(self, name, execute=False):
        return next(d for d in self.score(execute)["dimensions"] if d["name"] == name)

    def flow(self, index=0):
        return self.bundle["generation"]["drafts"][index]["flow"]

    def design(self):
        return self.bundle["generation"]["artifacts"][0]["data"]

    def test_all_golden_cases_score_and_real_runs_are_required_separately(self):
        for gold in self.data["goldens"]:
            with self.subTest(gold["id"]):
                bundle = fixture(gold)
                self.assertEqual("PASS", score_bundle(bundle, gold)["status"])
                self.assertEqual("INCONCLUSIVE", score_bundle(bundle, gold, True)["status"])
                add_execution(bundle)
                self.assertEqual("PASS", score_bundle(bundle, gold, True)["status"])

    def test_wrong_status_and_empty_checks_cannot_pass(self):
        self.flow(1)["testPoints"][0]["assertions"]["call0"][0]["expected"] = 200
        self.assertEqual("FAIL", self.score()["status"])

    def test_null_does_not_equal_missing_expected_or_false_or_zero(self):
        checks = self.flow(1)["testPoints"][0]["assertions"]["call0"]
        target = next(c for c in checks if c.get("path") == "$.data")
        del target["expected"]
        self.assertEqual("FAIL", self.score()["status"])
        self.assertNotEqual(canonical(False), canonical(0))
        self.assertNotEqual(canonical(True), canonical(1))
        self.assertEqual(canonical(200), canonical(200.0))

    def test_duplicating_normal_case_cannot_cover_missing_branch(self):
        original_operations = self.bundle["generation"]["drafts"][1]["operations"]
        self.bundle["generation"]["drafts"][1] = deepcopy(self.bundle["generation"]["drafts"][0])
        self.bundle["generation"]["drafts"][1]["operations"] += original_operations
        self.assertEqual(1, self.dimension("flowCoverage")["detail"]["matched"])
        self.assertEqual("FAIL", self.score()["status"])

    def test_unchanged_trace_cannot_hide_changed_input(self):
        self.flow(1)["testPoints"][0]["inputOverrides"] = {"call0": {"path.taskId": {"source": "literal", "value": 1}}}
        self.assertEqual("FAIL", self.dimension("flowCoverage")["status"])

    def test_covers_does_not_select_execution_path(self):
        flow = self.flow()
        extra = deepcopy(flow["nodes"][0])
        extra["id"] = "uncoveredButExecuted"
        flow["nodes"].append(extra)
        flow["steps"].append({"id": extra["id"], "mode": "SERIAL", "calls": [deepcopy(extra)]})
        flow["testPoints"][0]["assertions"][extra["id"]] = deepcopy(flow["testPoints"][0]["assertions"]["call0"])
        self.assertEqual("FAIL", self.score()["status"])

    def test_foreign_commit_and_navigation_only_evidence_are_rejected(self):
        for field, value in (("commitId", "b" * 40), ("kind", "SOURCE_INDEX"), ("text", "")):
            bundle = fixture(self.gold)
            bundle["generation"]["artifacts"][0]["data"]["sources"][0][field] = value
            self.assertEqual("FAIL", score_bundle(bundle, self.gold)["status"])

    def test_integral_float_coordinates_from_native_gson_maps_are_valid(self):
        self.design()["sources"][0]["lineEnd"] = 2.0
        self.assertEqual("PASS", self.dimension("sourceReferences")["status"])
        self.design()["sources"][0]["lineStart"] = True
        self.assertEqual("FAIL", self.dimension("sourceReferences")["status"])

    def test_collection_timeouts_are_inconclusive_with_partial_evidence_retained(self):
        self.bundle["collectionError"] = {"phase": "GENERATION", "kind": "TIMEOUT", "message": "deadline"}
        self.assertEqual("INCONCLUSIVE", self.score(True)["status"])
        self.bundle["collectionError"]["phase"] = "EXECUTION"
        self.bundle["executions"] = [{"flowId": "flow0", "testPointId": "point"}]
        self.assertEqual("INCONCLUSIVE", self.score(True)["status"])

    def test_fabricated_evidence_and_human_provenance_are_rejected(self):
        self.design()["testItems"][0]["evidenceIds"] = ["invented"]
        self.assertEqual("FAIL", self.dimension("sourceReferences")["status"])
        next(iter(self.flow()["testPoints"][0]["generatedFrom"]["expectationSources"].values()))["type"] = "HUMAN"
        self.assertEqual("FAIL", self.dimension("expectationProvenance")["status"])

    def test_source_gaps_and_partial_delivery_are_not_success(self):
        self.design()["testItems"][0]["gaps"] = [{"kind": "SOURCE_CONTINUATION", "description": "next page"}]
        self.assertEqual("FAIL", self.dimension("delivery")["status"])
        self.design()["testItems"][0]["gaps"] = [{"kind": "PRE_EXECUTION", "description": "data presence"}]
        self.assertEqual("PASS", self.dimension("delivery")["status"])
        self.bundle["generation"]["turns"][0]["delivery"]["state"] = "PARTIAL"
        self.assertEqual("FAIL", self.score()["status"])

    def test_old_turn_artifacts_do_not_satisfy_new_turn(self):
        self.bundle["generation"]["turns"].append({"id": "later", "state": "READY", "tasks": []})
        self.assertEqual("FAIL", self.score()["status"])

    def test_design_phase_observer_is_a_failure(self):
        self.bundle["generation"]["turns"][0]["tasks"].append({"id": "observer", "plan": {"action": "OBSERVE_RUN"}})
        self.assertEqual("FAIL", self.dimension("designIsolation")["status"])

    def test_business_property_must_match_and_legacy_projection_normalizes(self):
        gold = self.data["goldens"][2]
        bundle = fixture(gold)
        checks = bundle["generation"]["drafts"][0]["flow"]["testPoints"][0]["assertions"]["call0"]
        check = next(c for c in checks if c.get("path") == "$.data[*].projectId")
        check["path"] = "$.data[*].otherId"
        self.assertEqual("FAIL", score_bundle(bundle, gold)["status"])
        check["path"] = "$.body.data"
        check["expected"]["field"] = "projectId"
        self.assertEqual("PASS", score_bundle(bundle, gold)["status"])

    def test_additional_array_membership_is_not_a_contradictory_scalar_oracle(self):
        gold = self.data["goldens"][2]
        bundle = fixture(gold)
        point = bundle["generation"]["drafts"][0]["flow"]["testPoints"][0]
        point["assertions"]["call0"].append({"id": "extra", "kind": "JSON_CONTAINS_CONTEXT", "path": "$.data[*].projectId", "expected": {"key": "anotherProjectId", "type": "integer"}})
        point["generatedFrom"]["expectationSources"]["call0/extra"] = {"type": "CODE", "ref": "source/source0"}
        self.assertEqual("PASS", score_bundle(bundle, gold)["status"])

    def test_failed_assertions_keep_complete_execution_fact(self):
        add_execution(self.bundle)
        entry = self.bundle["executions"][0]
        entry["run"]["verdict"] = "FAIL"
        report = json.loads(entry["run"]["reportJson"])
        report["verdict"] = "FAIL"
        entry["run"]["reportJson"] = canonical(report)
        d = self.dimension("execution", True)
        self.assertEqual("FAIL", d["status"])
        self.assertTrue(d["detail"]["runs"][0]["executionComplete"])

    def test_unrelated_scenario_duplicate_run_and_changed_draft_fail(self):
        add_execution(self.bundle)
        self.bundle["executions"][0]["run"]["scenarioId"] = "another-scenario"
        self.assertEqual("FAIL", self.score(True)["status"])
        self.bundle["executions"].append(deepcopy(self.bundle["executions"][1]))
        self.assertEqual("FAIL", self.score(True)["status"])
        self.bundle["executions"][0]["confirmedFlow"]["definition"]["nodes"][0]["inputs"] = {}
        self.assertIn("original draft changed", str(self.dimension("execution", True)))

    def test_aggregate_pass_without_per_assertion_evidence_is_inconclusive(self):
        add_execution(self.bundle)
        entry = self.bundle["executions"][0]
        report = json.loads(entry["run"]["reportJson"])
        report["samples"] = []
        entry["run"]["reportJson"] = canonical(report)
        self.assertEqual("INCONCLUSIVE", self.score(True)["status"])

    def test_compiled_and_runtime_oracles_cannot_be_weakened(self):
        add_execution(self.bundle)
        entry = self.bundle["executions"][0]
        ir = json.loads(entry["scenario"]["irJson"])
        ir["steps"][0]["assertions"] = []
        entry["scenario"]["irJson"] = canonical(ir)
        self.assertIn("compiled assertions changed", str(self.dimension("execution", True)))

    def test_observer_cannot_replace_executor_verdict(self):
        add_execution(self.bundle)
        self.bundle["executions"][0]["session"]["artifacts"][1]["data"]["verdict"] = "FAIL"
        self.assertEqual("FAIL", self.score(True)["status"])

    def test_diagnostics_are_counted_but_not_mistaken_for_total_usage(self):
        self.design()["reads"] = [{"action": "MODEL_DIAGNOSTIC", "result": {"category": "JSON_SYNTAX", "completionTokens": 100}}]
        metrics = self.score()["metrics"]
        self.assertEqual(1, metrics["repairCount"])
        self.assertIsNone(metrics["usage"])

    def test_empty_coverage_and_inconclusive_samples_do_not_inflate_pass_rate(self):
        self.assertEqual(0, coverage([], [])["f1"])
        result = summarize([{"status": "PASS"}, {"status": "INCONCLUSIVE"}, {"status": "FAIL"}])
        self.assertEqual(1 / 3, result["passRate"])
        self.assertEqual(3, percentile([1, 2, 3, None], .95))
        self.assertIsNone(percentile([], .5))


class NativeClientFixture:
    def __init__(self, bundle):
        self.bundle = deepcopy(bundle)
        add_execution(self.bundle)
        self.entries = self.bundle["executions"]
        self.calls, self.index = [], -1

    def request(self, path, body=None):
        self.calls.append((path, deepcopy(body)))
        if path == run.API + "/flows":
            self.index += 1
            return self.entries[self.index]["confirmedFlow"]
        entry = self.entries[self.index]
        if path.endswith("/decision"):
            return entry["confirmedFlow"]
        if path == run.API + "/scenarios":
            return entry["scenario"]
        if path == run.AGENT:
            return {"id": "run-session", "revision": 0}
        if path.endswith("/messages"):
            return {"id": "run-session", "revision": 1, "turns": [{"state": "WAITING_EXECUTION", "tasks": [{"id": "run-task", "plan": {"action": "RUN_SCENARIO"}}]}]}
        if path.endswith("/commands/execute"):
            return entry["session"]
        if path.startswith(run.API + "/runs/"):
            return entry["run"]
        raise AssertionError(path)


class RunnerTest(unittest.TestCase):
    def test_live_failure_saves_full_attempt_plan_and_continues(self):
        data = run.dataset()
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            run.write_json(tmp / "context.json", fixture(data["goldens"][0])["context"])
            args = argparse.Namespace(context=str(tmp / "context.json"), api_url="http://localhost:8086", cases="task-branches", repeat=2,
                                      execute=True, timeout=1, poll_interval=.01)
            with patch.object(run.Client, "request", side_effect=TimeoutError("network timeout")), patch.object(run, "metadata", return_value={}), patch("builtins.print"):
                self.assertEqual(1, run.live(args, data, tmp / "out"))
            report = json.loads((tmp / "out/report.json").read_text())
            manifest = json.loads((tmp / "out/manifest.json").read_text())
            self.assertEqual({"INCONCLUSIVE": 2}, report["summary"]["counts"])
            self.assertEqual(2, len(manifest["samples"]))

    def test_replay_skipped_and_missing_xml_are_not_passes(self):
        data = run.dataset()
        data["replay"] = data["replay"][:2]
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            check = data["replay"][0]["checks"][0]
            cls, method = check["test"].rsplit(".", 1)
            def fake_process(command, **kwargs):
                xml = out / "junit" / check["module"] / "TEST-fixture.xml"
                xml.parent.mkdir(parents=True)
                xml.write_text(f'<testsuite><testcase classname="{cls}" name="{method}()" time="0"><skipped/></testcase></testsuite>')
                from unittest.mock import Mock
                process = Mock()
                process.wait.return_value = 0
                return process
            args = argparse.Namespace(cases=None, timeout=1)
            with patch.object(run.subprocess, "Popen", side_effect=fake_process), patch.object(run, "metadata", return_value={}), patch("builtins.print"):
                self.assertEqual(1, run.replay(args, data, out))
            report = json.loads((out / "report.json").read_text())
            self.assertEqual({"INCONCLUSIVE": 2}, report["summary"]["counts"])

    def test_comparison_rejects_changed_dataset_and_reports_regressions(self):
        baseline = {"datasetVersion": "v1", "datasetDigest": "digest", "mode": "live", "summary": {"passRate": 1},
                    "results": [{"id": "one", "status": "PASS", "scope": "DESIGN", "evidenceLevel": "NATIVE_ARTIFACTS"}]}
        candidate = deepcopy(baseline)
        candidate["results"][0]["status"] = "INCONCLUSIVE"
        candidate["summary"]["passRate"] = 0
        self.assertEqual(1, run.compare_reports(baseline, candidate)["regressions"])
        candidate["datasetDigest"] = "modified"
        with self.assertRaises(ValueError):
            run.compare_reports(baseline, candidate)

    def test_native_execution_preserves_drafts_and_uses_explicit_execute(self):
        gold = run.dataset()["goldens"][0]
        bundle = fixture(gold)
        before = canonical(bundle["generation"])
        client = NativeClientFixture(bundle)
        run.execute_candidates(client, bundle, argparse.Namespace(timeout=1, poll_interval=.01), lambda: None)
        self.assertEqual(before, canonical(bundle["generation"]))
        self.assertEqual(2, len([p for p, _ in client.calls if p.endswith("/commands/execute")]))
        self.assertEqual("PASS", score_bundle(bundle, gold, True)["status"])

    def test_preparation_scripts_prevent_all_execution_writes(self):
        bundle = fixture(run.dataset()["goldens"][0])
        bundle["generation"]["drafts"][1]["flow"]["nodes"][0]["preparation"] = {"script": "no"}
        client = NativeClientFixture(bundle)
        with self.assertRaises(ValueError):
            run.execute_candidates(client, bundle, argparse.Namespace(), lambda: None)
        self.assertEqual([], client.calls)

    def test_poll_stops_on_deadline_and_retains_last_snapshot(self):
        session = {"id": "pending", "turns": [{"state": "RUNNING", "tasks": []}]}
        snapshots = []
        with patch.object(run.time, "monotonic", side_effect=[0, 2]):
            with self.assertRaises(TimeoutError):
                run.poll(None, session, 1, .01, snapshots.append)
        self.assertEqual([session], snapshots)

    def test_offline_manifest_keeps_missing_samples_in_denominator(self):
        data = run.dataset()
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            run.write_json(tmp / "bundle.json", fixture(data["goldens"][0]))
            run.write_json(tmp / "manifest.json", {"formatVersion": 1, "samples": [{"id": "one", "caseId": data["goldens"][0]["id"], "artifact": "bundle.json"}]})
            out = tmp / "report"
            run.write_json(tmp / "verification.json", verification_fixture())
            args = argparse.Namespace(manifest=str(tmp / "manifest.json"), cases=None, require_execution=False, verification=str(tmp / "verification.json"))
            with patch.object(run, "metadata", return_value={}), patch("builtins.print"):
                self.assertEqual(1, run.score(args, data, out))
            report = json.loads((out / "report.json").read_text())
            self.assertEqual(3, report["summary"]["samples"])
            self.assertEqual(1 / 3, report["summary"]["passRate"])


if __name__ == "__main__":
    unittest.main()
