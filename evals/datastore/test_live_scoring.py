import copy
import json
from pathlib import Path
import tempfile
import unittest
from live_scoring import semantic_issues, score


class LiveScoringTest(unittest.TestCase):
    def setUp(self):
        self.corpus = json.loads(Path(__file__).with_name("live_cases.json").read_text())
        self.task = self.corpus["cases"][1]
        self.plan = {"kind": "SQL", "connection": {"repositoryKey": "repo", "modulePath": "module", "connectionId": "sql"},
                     "sql": {"table": "orders", "count": True, "columns": [], "where": [
                         {"column": "id", "operator": "EQ", "value": {"source": "context", "value": "order.id"}},
                         {"column": "tenant_id", "operator": "EQ", "value": {"source": "context", "value": "tenant.id"}}]},
                     "expect": {"path": "$.rows[0].count", "operator": "EQ", "value": {"source": "literal", "value": 1}}}

    def test_count_presence_and_missing_tenant_do_not_become_generation_success(self):
        self.assertEqual([], semantic_issues(self.task, self.plan))
        weak = copy.deepcopy(self.plan)
        weak["expect"].update(operator="EXISTS", value=None)
        self.assertTrue(semantic_issues(self.task, weak))
        weak = copy.deepcopy(self.plan)
        weak["sql"]["where"].pop()
        self.assertTrue(semantic_issues(self.task, weak))

    def test_empty_run_keeps_all_tasks_and_faults_in_denominators(self):
        with tempfile.TemporaryDirectory() as folder:
            result = score(Path(folder), self.corpus)
        self.assertEqual(12, result["overall"]["tasks"])
        self.assertEqual(19, result["overall"]["validFaults"])
        self.assertEqual(19, result["overall"]["unattempted"])
        self.assertEqual(0, result["overall"]["generationCorrect"])

    def test_infrastructure_failure_is_never_a_detection(self):
        with tempfile.TemporaryDirectory() as folder:
            out = Path(folder)
            (out / "generation-frozen.json").write_text(json.dumps({self.task["id"]: "frozen"}))
            trial = out / "trials" / self.task["id"]
            trial.mkdir(parents=True)
            (trial / "generation.json").write_text(json.dumps({"status": "GENERATED", "suggestion": {"plan": self.plan, "questions": []}}))
            for variant, verdict, code in [("reference", "PASS", "200"), ("sql_missing", "INCONCLUSIVE", "VERIFY_ERROR"), ("sql_duplicate", "FAIL", "VERIFY_MISMATCH")]:
                path = trial / "runs" / variant
                path.mkdir(parents=True)
                (path / "evidence.json").write_text(json.dumps({"candidateHash": "frozen", "httpObserved": True, "oracleTruth": variant == "reference",
                    "result": {"verdict": verdict, "samples": [{"label": "verify:pay:store0", "responseCode": code}]}}))
            result = score(out, self.corpus)
        self.assertEqual(1, result["overall"]["detected"])
        self.assertEqual(1, result["overall"]["inconclusive"])
        self.assertEqual(17, result["overall"]["unattempted"])


if __name__ == "__main__":
    unittest.main()
