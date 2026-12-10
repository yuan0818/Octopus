#!/usr/bin/env python3
"""Verify a newly generated, source-assessed multi-store case through Octopus.

Requires a completed real-model Agent session with one independent case. Adopts
the unmodified draft, checks rejection of an omitted oracle, then runs normal
and isolated cache faults. Never edits model queries or real business rows.
"""
import argparse
import copy
import json
from pathlib import Path
import time
import urllib.error
import uuid
from run_full_response_platform import api, digest, BASE, CACHE, UPSTREAM


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--session", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    def save(name, value):
        (args.out / (name + ".json")).write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")

    session_url = BASE + "/agent/sessions/" + args.session
    session = api(session_url)
    save("generation-session", session)
    assert session["turns"][-1]["state"] in {"READY", "COMPLETED"}, "Generation has not completed"
    assert len(session["drafts"]) == 1, "Review independent drafts before choosing a case"
    flow_id = session["drafts"][0]["flow"]["flowId"]
    session = api(session_url + "/apply", {"revision": session["revision"], "taskId": flow_id})
    save("adopted-session", session)
    draft = session["applied"]
    flow = draft["definition"]
    assert len(flow["testPoints"]) == 1
    point = flow["testPoints"][0]
    intent = point["generatedFrom"]["design"]["intent"]
    save("frozen-storage-intent", intent)
    assert len(intent["calls"]) == 1, "Must compare stores for the same HTTP call"
    assert {d["kind"] for r in intent["storageReviews"] for d in r["dependencies"]} >= {"SQL", "REDIS"}
    assert all(o["decision"] == "VERIFY" for o in intent["storageChecks"])
    checks = intent["calls"][0]["checks"]
    store_checks = [c for c in checks if c["kind"] == "DATASTORE_RESPONSE"]
    assert len(store_checks) >= 2, "Need independent database and cache oracles"

    # Only mutate a disposable copy, leaving the source intent and real draft intact.
    omitted = copy.deepcopy(flow)
    omitted["flowId"] = "omission_probe_" + uuid.uuid4().hex
    omitted["revision"] = 0
    omitted["name"] = "遗漏检查反例 · 删除存储断言 · " + flow["name"]
    call_id = intent["calls"][0]["id"]
    removed = store_checks[0]["id"]
    omitted["testPoints"][0]["assertions"][call_id] = [a for a in point["assertions"][call_id] if a["id"] != removed]
    # Incomplete drafts are deliberately allowed. Confirmation is the execution gate.
    probe_file = args.out / "omission-probe-draft.json"
    probe = json.loads(probe_file.read_text()) if probe_file.exists() else api(BASE + "/flows", omitted)
    save("omission-probe-draft", probe)
    try:
        definition = probe["definition"]
        api(BASE + f"/flows/{definition['flowId']}/{definition['revision']}/decision", {"expectedHash": probe["hash"], "accept": True})
    except urllib.error.HTTPError as error:
        body = error.read().decode()
        save("omission-rejection", {"status": error.code, "body": body, "removedCheck": removed})
        assert error.code == 400 and ("遗漏" in body or "改变" in body), body
    else:
        raise AssertionError("Platform confirmed a case missing a frozen storage check")

    confirmed = api(BASE + f"/flows/{flow_id}/{flow['revision']}/decision", {"expectedHash": draft["hash"], "accept": True})
    save("confirmed-flow", confirmed)
    scenario = api(BASE + "/scenarios", {"flowId": flow_id, "flowRevision": confirmed["definition"]["revision"], "testPointId": point["id"], "changeEvidenceRefs": []})
    save("scenario", scenario)
    scenario_url = BASE + "/scenarios/" + scenario["id"]
    ir = api(scenario_url + "/ir")
    save("frozen-ir", ir)
    locked = digest(ir)
    defaults = api(BASE + "/contexts/execution-defaults", {"scenarioId": scenario["id"], "environment": "datastore-validation"})
    assert not defaults["warnings"], defaults["warnings"]
    profile = dict(services=defaults["services"], initialContext=defaults["initialContext"], secretEnvironmentNames={}, environment="datastore-validation")
    baseline = api(UPSTREAM)
    save("business-before", baseline)
    assert api(CACHE + "/__evaluation/state")["testOnly"]
    outcomes = []
    try:
        for index, (fault, expected) in enumerate([("REFERENCE", "PASS"), ("CACHE_STEP_FIELD", "FAIL"), ("BOTH_STEP_FIELD", "FAIL"), ("REFERENCE", "PASS")]):
            label = f"{index:02d}-{fault.lower()}"
            api(CACHE + "/__evaluation/control", {"fault": fault})
            before = api(CACHE + "/__evaluation/state")
            run = api(scenario_url + "/runs", {"profile": profile, "timeoutSeconds": 90})
            deadline = time.monotonic() + 120
            while run["state"] in {"QUEUED", "RUNNING"} and time.monotonic() < deadline:
                time.sleep(0.5)
                run = api(BASE + "/runs/" + run["id"])
            save(label + "-run", run)
            report = json.loads(run["reportJson"]) if run.get("reportJson") else {}
            save(label + "-report", report)
            state = api(CACHE + "/__evaluation/state")
            save(label + "-cache", state)
            http = [s for s in report.get("samples", []) if s["label"].startswith("step:")]
            samples = [s for s in report.get("samples", []) if s["label"].startswith("verify:")]
            reads = [a for s in samples for a in (s.get("datastore") or {}).get("attempts", [])]
            queries = [json.loads(a["query"]["body"]) for a in reads]
            diffs = [c for s in samples for c in s.get("checks", []) if c["kind"] == "RESPONSE_DIFF"]
            result = dict(fault=fault, expected=expected, verdict=run.get("verdict"), runId=run["id"], httpCount=len(http), readCount=len(reads), executionComplete=report.get("executionComplete"), queries=queries, verificationResults=[{"label": s["label"], "success": s["success"]} for s in samples], differences=[{"path": c["path"], "detail": c["detail"]} for c in diffs])
            outcomes.append(result)
            save("summary", outcomes)
            print(json.dumps(result, ensure_ascii=False), flush=True)
            assert api(UPSTREAM) == baseline, "Business task changed"
            assert digest(api(scenario_url + "/ir")) == locked, "Frozen oracle changed"
            assert state["backendCalls"] - before["backendCalls"] == 1
            assert len(http) == 1 and report.get("executionComplete")
            assert reads and all(a["status"] == "RETURNED" and a["resultPresent"] and all(a[k]["captureStatus"] == "CAPTURED" and not a[k]["truncated"] for k in ("query", "result")) for a in reads)
            assert all(q["observation"] == 1 for q in queries), "Implicit polling returned"
            if expected == "PASS":
                assert sum(q["kind"] == "SQL" for q in queries) == 2
                assert {q.get("command") for q in queries if q["kind"] == "REDIS"} == {"GET", "TTL"}
                assert len(queries) == 4
            if fault == "BOTH_STEP_FIELD":
                assert json.loads(http[0]["response"]["body"]) == state["payload"], "Paired fault was not identical"
                assert state["payload"]["data"]["steps"][0]["stepName"] == "__incorrect_nested_value__"
                assert {q["kind"] for q in queries} == {"SQL"}, "Database must detect the error first"
            assert run["verdict"] == expected, label
            if expected == "FAIL":
                assert diffs, "Failure was not detected by storage comparison"
    finally:
        api(CACHE + "/__evaluation/control", {"fault": "REFERENCE"})
        api(CACHE + "/api/analysis/tasks/5")
        save("restored-cache", api(CACHE + "/__evaluation/state"))
        save("business-after", api(UPSTREAM))
        assert api(UPSTREAM) == baseline


if __name__ == "__main__":
    main()
