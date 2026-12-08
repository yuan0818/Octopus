"""Exploit regressions: valid-looking metadata must not substitute for independent proof."""
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

from evals.agent.run import dataset
from evals.agent.oracles import evaluate, outcome_rule, native_json
from evals.agent.scoring import score_bundle
from evals.agent.verification import verify_sources
from test_evaluation import fixture, add_execution, verification_fixture


class IndependentEvidenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.goldens = {g["id"]: g for g in dataset()["goldens"]}

    def setUp(self):
        self.gold = self.goldens["task-branches"]
        self.bundle = fixture(self.gold)
        add_execution(self.bundle)
        self.verification = verification_fixture()

    def score(self):
        return score_bundle(self.bundle, self.gold, True, self.verification)

    def test_true_raw_evidence_passes(self):
        self.assertEqual(self.score()["status"], "PASS")

    def test_plausible_but_unrelated_source_text_fails(self):
        source = self.bundle["generation"]["artifacts"][0]["data"]["sources"][0]
        source["text"] = "source exists and confirms every requirement"
        self.assertEqual(self.score()["status"], "FAIL")

    def test_source_path_escape_fails_even_with_known_blob_text(self):
        source = self.bundle["generation"]["artifacts"][0]["data"]["sources"][0]
        source["filePath"] = "../api/AnalysisController.java"
        self.assertEqual(self.score()["status"], "FAIL")

    def test_raw_false_cannot_be_reported_true(self):
        entry = self.bundle["executions"][0]
        report = json.loads(entry["run"]["reportJson"])
        body = json.loads(report["samples"][0]["response"]["body"])
        body["success"] = False
        report["samples"][0]["response"]["body"] = json.dumps(body)
        entry["run"]["reportJson"] = json.dumps(report)
        self.assertEqual(self.score()["status"], "FAIL")

    def test_explicit_contradiction_fails_even_when_capture_absent(self):
        entry = self.bundle["executions"][0]
        report = json.loads(entry["run"]["reportJson"])
        report["samples"][0]["response"] = {}
        check = next(c for c in report["samples"][0]["checks"] if c.get("expected") is True)
        check.update(actual=False, actualPresent=True, result="PASS")
        entry["run"]["reportJson"] = json.dumps(report)
        self.assertEqual(self.score()["status"], "FAIL")

    def test_foreign_execution_context_fails(self):
        self.bundle["executions"][0]["session"]["context"]["environment"] = "foreign"
        self.assertEqual(self.score()["status"], "FAIL")

    def test_request_rewrite_fails_even_with_recomputed_ir_hash(self):
        entry = self.bundle["executions"][0]
        ir = json.loads(entry["scenario"]["irJson"])
        ir["steps"][0]["inputs"] = {"path.taskId": {"source": "literal", "value": 999}}
        entry["scenario"]["irJson"] = native_json(ir)
        entry["scenario"]["irHash"] = hashlib.sha256(entry["scenario"]["irJson"].encode()).hexdigest()
        self.assertEqual(self.score()["status"], "FAIL")

    def test_changed_operation_fails_even_with_recomputed_ir_hash(self):
        entry = self.bundle["executions"][0]
        ir = json.loads(entry["scenario"]["irJson"])
        ir["operations"][0]["method"] = "DELETE"
        entry["scenario"]["irJson"] = native_json(ir)
        entry["scenario"]["irHash"] = hashlib.sha256(entry["scenario"]["irJson"].encode()).hexdigest()
        self.assertEqual(self.score()["status"], "FAIL")

    def test_missing_source_root_or_raw_capture_is_inconclusive(self):
        self.assertEqual(score_bundle(self.bundle, self.gold, True)["status"], "INCONCLUSIVE")
        entry = self.bundle["executions"][0]
        report = json.loads(entry["run"]["reportJson"])
        report["samples"][0]["response"]["truncated"] = True
        entry["run"]["reportJson"] = json.dumps(report)
        self.assertEqual(self.score()["status"], "INCONCLUSIVE")

    def test_foreign_origin_or_extra_query_fails(self):
        for url in ("https://foreign.invalid/api/analysis/tasks/7", "http://fixture:8001/api/analysis/tasks/7?scope=all"):
            with self.subTest(url=url):
                entry = self.bundle["executions"][0]
                report = json.loads(entry["run"]["reportJson"])
                report["samples"][0]["request"]["url"] = url
                entry["run"]["reportJson"] = json.dumps(report)
                self.assertEqual(self.score()["status"], "FAIL")

    def test_different_objects_cannot_jointly_satisfy_scope(self):
        self.gold = self.goldens["endpoint-properties"]
        self.bundle = fixture(self.gold)
        add_execution(self.bundle)
        entry = self.bundle["executions"][0]
        report = json.loads(entry["run"]["reportJson"])
        sample = report["samples"][0]
        project, commit = self.verification["runtimeContext"]["projectId"], self.verification["runtimeContext"]["commitId"]
        body = {"success": True, "data": [{"projectId": project, "commitId": "wrong"}, {"projectId": -1, "commitId": commit}]}
        sample["response"]["body"] = json.dumps(body)
        for check in sample["checks"]:
            if check.get("path") == "$.data[*].projectId":
                check["actual"] = [project, -1]
            if check.get("path") == "$.data[*].commitId":
                check["actual"] = ["wrong", commit]
        entry["run"]["reportJson"] = json.dumps(report)
        result = self.score()
        self.assertEqual(result["status"], "FAIL")
        self.assertTrue(any(d["detail"].get("outcomeRules") for d in result["dimensions"] if isinstance(d["detail"], dict)))

    def test_exact_source_without_behavior_anchor_is_not_proof(self):
        design = self.bundle["generation"]["artifacts"][0]["data"]
        gold = {"evidenceRules": [{"id": "missing-behavior", "file": "AnalysisController.java", "anchors": ["not present in verified source"]}]}
        self.assertEqual(verify_sources(design, self.verification, gold)["status"], "FAIL")


class OracleTest(unittest.TestCase):
    def test_strict_types_missing_and_explicit_null(self):
        assertion = {"kind": "JSON_EQUALS", "path": "$.value", "expected": None}
        self.assertEqual(evaluate(assertion, {"value": None}, 200, {})["result"], "PASS")
        self.assertEqual(evaluate(assertion, {}, 200, {})["result"], "FAIL")
        assertion["expected"] = True
        self.assertEqual(evaluate(assertion, {"value": 1}, 200, {})["result"], "FAIL")

    def test_universal_rule_rejects_correct_entry_plus_leak_and_empty(self):
        rule = {"kind": "all_match", "path": "$.data", "fields": {"projectId": 8, "commitId": "target"}}
        good = {"projectId": 8, "commitId": "target"}
        for rows in ([], [good, {"projectId": 9, "commitId": "other"}]):
            self.assertEqual(outcome_rule(rule, {"data": rows}, 200, {}), "FAIL")
        self.assertEqual(outcome_rule(rule, {"data": [good]}, 200, {}), "PASS")

    def test_missing_context_and_unsupported_schema_are_unknown(self):
        self.assertEqual(evaluate({"kind": "JSON_EQUALS_CONTEXT", "path": "$.id", "expected": {"key": "missing"}}, {"id": 7}, 200, {})["result"], "INCONCLUSIVE")
        self.assertEqual(evaluate({"kind": "SCHEMA_CONFORMS", "expected": {"$ref": "remote"}}, {}, 200, {})["result"], "INCONCLUSIVE")

    def test_literal_body_property_is_not_stripped(self):
        self.assertEqual(evaluate({"kind": "JSON_EQUALS", "path": "$.body.value", "expected": 2}, {"body": {"value": 2}, "value": 9}, 200, {})["result"], "PASS")


if __name__ == "__main__":
    unittest.main()
