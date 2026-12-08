#!/usr/bin/env python3
"""Paired native-platform runs against the local, test-only Octopus cache adapter.

Generate/review the new scenario first. This runner never edits either frozen oracle.
Its context JSON is a platform Agent Context, not credentials. Fault definitions are
private evaluator input; do not attach them to LLM generation requests.
"""
import argparse
import hashlib
import json
from pathlib import Path
import time
import urllib.request
import uuid


def api(url, body=None):
    request = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenario", required=True)
    parser.add_argument("--baseline-scenario", required=True)
    parser.add_argument("--context", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--new-only", action="store_true", help="Run only the new scenario; retain previously recorded baseline evidence")
    parser.add_argument("--require-batched", action="store_true", help="Verify shared reads and per-field evidence for the two-field fixture")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    base = "http://127.0.0.1:8086/api/business-testing"
    cache = "http://127.0.0.1:18088"
    upstream = "http://127.0.0.1:8080/api/analysis/tasks/5"
    suite = json.loads(Path(__file__).with_name("platform_consistency_cases.json").read_text())
    context = json.loads(args.context.read_text())
    assert context["environment"] == "datastore-validation"
    assert api(cache + "/__evaluation/state")["testOnly"] is True

    def save(name, data):
        (args.out / (name + ".json")).write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")

    before = api(upstream)
    save("preflight-api", before)
    save("suite", suite)
    candidates = {}
    for name, scenario in [("old", args.baseline_scenario), ("new", args.scenario)]:
        ir = api(base + "/scenarios/" + scenario + "/ir")
        save(name + "-ir", ir)
        candidates[name] = (scenario, ir, digest(ir))
    # Independent coverage score: match output path to expected storage column, not description.
    ir = candidates["new"][1]
    pairs = set()
    for step in ir["steps"]:
        outputs = {o["key"]: o["path"] for o in step["outputs"]}
        for check in step["assertions"]:
            if check["kind"] != "DATASTORE_VERIFY":
                continue
            plan = check["expected"]
            expected = plan["expect"]
            if expected.get("value", {}).get("source") != "response" or expected["operator"] != "EQ":
                continue
            path = outputs.get(expected["value"]["value"])
            for field in suite["fields"]:
                if path != field["responsePath"]:
                    continue
                if plan["kind"] == "SQL" and plan["sql"]["table"] == "analysis_task" and not plan["sql"]["count"] and expected["path"] == "$.rows[0]." + field["sqlColumn"]:
                    pairs.add(("SQL", path))
                if plan["kind"] == "REDIS" and plan["redis"]["command"] == "GET" and plan["redis"]["keyPrefix"] == "octopus:analysis-task:self-validation:" and expected["path"] == field["redisPath"]:
                    pairs.add(("REDIS", path))
    save("generated-coverage", {"expectedFieldChecks": 4, "actualFieldChecks": len(pairs), "pairs": sorted(pairs)})
    assert len(pairs) == 4, "Generation did not cover all requested response/storage field pairs"

    results = []

    def execute(candidate, fault, label):
        scenario, ir, locked = candidates[candidate]
        assert digest(api(base + "/scenarios/" + scenario + "/ir")) == locked
        save(label + "-control", api(cache + "/__evaluation/control", {"fault": fault}))
        state_before = api(cache + "/__evaluation/state")
        ctx = dict(context, flowId=ir["flowId"], flowRevision=ir["flowRevision"], scenarioId=scenario,
                   runId=None, testPointId=ir["testPointId"])
        chat = str(uuid.uuid4())
        session = api(base + "/agent/sessions", dict(id=chat, title="字段一致性对照 " + label, context=ctx, draft=None))
        session = api(base + "/agent/sessions/" + chat + "/messages", dict(requestId=str(uuid.uuid4()),
            revision=session["revision"], context=ctx, documents=[], builtinTask="RUN_SCENARIO",
            content="执行当前已确认场景，保留原始查询、预期与运行判定。测试适配层已准备好；不要改写用例或更新业务任务。"))
        deadline = time.monotonic() + 300
        authorized = False
        while time.monotonic() < deadline:
            session = api(base + "/agent/sessions/" + chat)
            turn = session["turns"][-1]
            if turn["state"] == "WAITING_EXECUTION" and not authorized:
                task = next(t for t in turn["tasks"] if t["plan"]["action"] == "RUN_SCENARIO")
                api(base + "/agent/sessions/" + chat + "/commands/execute", dict(revision=session["revision"], taskId=task["id"]))
                authorized = True
            if turn["state"] in {"READY", "FAILED", "NEEDS_INPUT", "PAUSED"}:
                break
            time.sleep(1)
        else:
            save(label + "-session", session)
            raise TimeoutError("Inspect unfinished platform chat " + chat)
        save(label + "-session", session)
        assert turn["state"] == "READY", turn.get("error") or turn["state"]
        run_id = next(t["childId"] for t in turn["tasks"] if t["plan"]["action"] == "RUN_SCENARIO")
        run = api(base + "/runs/" + run_id)
        report = json.loads(run["reportJson"])
        save(label + "-run", run)
        save(label + "-report", report)
        state = api(cache + "/__evaluation/state")
        save(label + "-cache", state)
        assert state["fault"] == fault and state["backendCalls"] - state_before["backendCalls"] == 1
        assert api(upstream) == before, "Real task changed: experiment is not comparable"
        assert digest(api(base + "/scenarios/" + scenario + "/ir")) == locked
        assert report["executionComplete"] and len([s for s in report["samples"] if s["label"].startswith("step:")]) == 1
        samples = [s for s in report["samples"] if s["label"].startswith("verify:")]
        for sample in samples:
            trace = sample["datastore"]
            assert trace["attemptCount"] == len(trace["attempts"]) and not trace["omittedAttempts"]
            for attempt in trace["attempts"]:
                assert attempt["status"] == "RETURNED" and attempt["resultPresent"]
                for key in ("query", "result"):
                    assert attempt[key]["captureStatus"] == "CAPTURED" and not attempt[key]["truncated"]
        if args.require_batched and candidate == "new":
            for sample in samples:
                trace = sample["datastore"]
                query = json.loads(trace["attempts"][0]["query"]["body"])
                expected_size = 1 if query.get("command") == "TTL" else 2
                assert len(sample["checks"]) == len(trace["checkIds"]) == expected_size
                assert all(c["observationAttempt"] == trace["attemptCount"] for c in sample["checks"])
                for attempt in trace["attempts"]:
                    q = json.loads(attempt["query"]["body"])
                    assert q["comparisonCount"] == expected_size and q["checkIds"] == trace["checkIds"]
                    if q["kind"] == "SQL":
                        assert q["statement"] == "SELECT `branch`, `current_step` FROM `analysis_task` WHERE `id` = ? LIMIT 101"
                        assert len(q["parameters"]) == 1 and q["parameters"][0]["value"] == 5
                    if q["kind"] == "REDIS" and q["command"] == "GET":
                        assert len(q["comparisons"]) == 2
            if fault == "REFERENCE":
                assert len(samples) == 3 and sum(s["datastore"]["attemptCount"] for s in samples) == 3
        failures = [c for s in samples if s["responseCode"] == "VERIFY_MISMATCH" for c in s["checks"] if c["result"] == "FAIL"]
        row = dict(candidate=candidate, fault=fault, runId=run_id, chatId=chat, verdict=run["verdict"],
                   frozenIrSha256=locked, failures=failures, datastoreQueries=sum(s["datastore"]["attemptCount"] for s in samples),
                   datastoreGroups=len(samples), fieldChecks=sum(len(s["checks"]) for s in samples))
        results.append(row)
        save("results", results)
        print(json.dumps(row, ensure_ascii=False), flush=True)
        if candidate == "old" or fault == "REFERENCE":
            assert run["verdict"] == "PASS"
        else:
            detector = next(f["expectedDetector"] for f in suite["faults"] if f["mode"] == fault)
            assert run["verdict"] == "FAIL" and any(c["kind"] == detector and c.get("expectedSource") == "API_RESPONSE" for c in failures)
        return row

    try:
        if not args.new_only:
            execute("old", "REFERENCE", "old-normal")
        execute("new", "REFERENCE", "new-normal")
        for fault in suite["faults"]:
            for candidate in (("new",) if args.new_only else ("old", "new")):
                execute(candidate, fault["mode"], candidate + "-" + fault["mode"].lower())
    finally:
        save("restore-control", api(cache + "/__evaluation/control", {"fault": "REFERENCE"}))
    execute("new", "REFERENCE", "new-restored")
    save("postflight-api", api(upstream))
    print("PAIRED_PLATFORM_RUNS_COMPLETE", flush=True)


if __name__ == "__main__":
    main()
