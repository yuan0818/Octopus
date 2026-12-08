#!/usr/bin/env python3
"""Evaluate frozen LLM-generated full-response scenarios through Octopus's normal run API.

Never edits generated queries or real business rows. Faults live only in platform_cache.py.
Generation, adoption and review are recorded separately; --scenarios contains SQL/REDIS IDs.
"""
import argparse
import hashlib
import json
from pathlib import Path
import time
import urllib.request

BASE = "http://127.0.0.1:8086/api/business-testing"
CACHE = "http://127.0.0.1:18088"
UPSTREAM = "http://127.0.0.1:8080/api/analysis/tasks/5"


def api(url, body=None):
    request = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenarios", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--normal-only", action="store_true")
    args = parser.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)

    def save(name, value):
        (args.out / (name + ".json")).write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")

    scenarios = json.loads(args.scenarios.read_text())
    baseline = api(UPSTREAM)
    save("business-before", baseline)
    assert len(baseline["data"]["steps"]) >= 2 and baseline["data"]["errorMessage"] is None
    assert api(CACHE + "/__evaluation/state")["testOnly"]
    suffixes = ["ID", "NULL_VALUE", "MISSING_FIELD", "EXTRA_FIELD", "TIME", "MISSING_STEP", "DUPLICATE_STEP", "EXTRA_STEP", "STEP_FIELD", "MESSAGE"]
    outcomes = []
    try:
        for kind, scenario in scenarios.items():
            ir = api(BASE + "/scenarios/" + scenario + "/ir")
            locked = digest(ir)
            save(kind.lower() + "-ir", ir)
            defaults = api(BASE + "/contexts/execution-defaults", {"scenarioId": scenario, "environment": "datastore-validation"})
            assert not defaults["warnings"], defaults["warnings"]
            profile = dict(services=defaults["services"], initialContext=defaults["initialContext"], secretEnvironmentNames={}, environment="datastore-validation")
            suite = [("REFERENCE", "PASS")]
            if not args.normal_only:
                suite += [("API_REORDER", "PASS")] + [("API_" + suffix, "FAIL") for suffix in suffixes]
                if kind == "REDIS":
                    suite += [("CACHE_" + suffix, "FAIL") for suffix in ("NULL_VALUE", "MISSING_FIELD", "TIME", "MISSING_STEP", "DUPLICATE_STEP", "STEP_FIELD")]
                suite += [("BOTH_STEP_FIELD", "FAIL" if kind == "SQL" else "PASS"), ("REFERENCE", "PASS")]
            for index, (fault, expected) in enumerate(suite):
                label = f"{kind.lower()}-{index:02d}-{fault.lower()}"
                api(CACHE + "/__evaluation/control", {"fault": fault})
                before_cache = api(CACHE + "/__evaluation/state")
                run = api(BASE + "/scenarios/" + scenario + "/runs", {"profile": profile, "timeoutSeconds": 90})
                deadline = time.monotonic() + 120
                while run["state"] in {"QUEUED", "RUNNING"} and time.monotonic() < deadline:
                    time.sleep(0.5)
                    run = api(BASE + "/runs/" + run["id"])
                save(label + "-run", run)
                report = json.loads(run["reportJson"]) if run.get("reportJson") else {}
                save(label + "-report", report)
                cache = api(CACHE + "/__evaluation/state")
                save(label + "-cache", cache)
                samples = [s for s in report.get("samples", []) if s["label"].startswith("verify:")]
                queries = [a for s in samples for a in (s.get("datastore") or {}).get("attempts", [])]
                diffs = [c for s in samples for c in s.get("checks", []) if c["kind"] == "RESPONSE_DIFF"]
                http_failures = [c for s in report.get("samples", []) if s["label"].startswith("step:") for c in (s.get("checks") or []) if c["result"] == "FAIL"]
                result = dict(kind=kind, fault=fault, expected=expected, verdict=run["verdict"], runId=run["id"],
                              executionComplete=report.get("executionComplete"), readCount=len(queries),
                              detectedBy="DATASTORE" if diffs else "HTTP_CHECK" if http_failures else None,
                              differences=[dict(path=c["path"], detail=c["detail"]) for c in diffs])
                outcomes.append(result)
                save("summary", outcomes)
                print(json.dumps(result, ensure_ascii=False), flush=True)
                assert api(UPSTREAM) == baseline, "Business task changed during evaluation"
                assert digest(api(BASE + "/scenarios/" + scenario + "/ir")) == locked, "Frozen oracle changed"
                assert cache["backendCalls"] - before_cache["backendCalls"] == 1
                assert report.get("executionComplete"), "Execution incomplete"
                # The generated request-ID assertion runs first. Preserve fail-fast semantics and
                # never count that early rejection as a datastore comparison that did not execute.
                assert queries or (fault == "API_ID" and http_failures and run["verdict"] == "FAIL"), "Datastore evidence missing"
                assert all(a["status"] == "RETURNED" and a["resultPresent"] and all(a[k]["captureStatus"] == "CAPTURED" and not a[k]["truncated"] for k in ("query", "result")) for a in queries)
                assert run["verdict"] == expected, f"Unexpected verdict: {label}"
    finally:
        api(CACHE + "/__evaluation/control", {"fault": "REFERENCE"})
        api(CACHE + "/api/analysis/tasks/5")
        save("restored-cache", api(CACHE + "/__evaluation/state"))
        save("business-after", api(UPSTREAM))
        assert api(UPSTREAM) == baseline


if __name__ == "__main__":
    main()
