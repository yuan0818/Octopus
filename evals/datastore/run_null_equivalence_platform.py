#!/usr/bin/env python3
"""Exercise explicit null omission rules via Octopus tools, saved scenarios and JMeter.

Creates manual test copies of supplied SQL/REDIS scenarios. Existing oracles and
business rows are untouched. Faults only affect the isolated platform_cache.py fixture.
This validates runtime behavior, not LLM generation accuracy.
"""
import argparse
import copy
import json
from pathlib import Path
import time
import uuid
from run_full_response_platform import api, digest, BASE, CACHE, UPSTREAM


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenarios", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    def save(name, data):
        (args.out / (name + ".json")).write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")

    sources = json.loads(args.scenarios.read_text())
    assert set(sources) == {"SQL", "REDIS"}
    baseline = api(UPSTREAM)
    assert baseline["data"]["repoConfigId"] is None
    assert api(CACHE + "/__evaluation/state")["testOnly"]
    save("business-before", baseline)
    frozen = {kind: api(BASE + "/scenarios/" + scenario + "/ir") for kind, scenario in sources.items()}
    outcomes = []
    copies = {}
    try:
        for kind, ir in frozen.items():
            flow = copy.deepcopy(api(BASE + "/flows/" + ir["flowId"] + "/" + str(ir["flowRevision"]))["definition"])
            flow["flowId"] = "null_equivalence_" + kind.lower() + "_" + uuid.uuid4().hex[:8]
            flow["revision"] = 0
            flow["name"] = "空值序列化兼容验证 · " + kind

            def patch(node):
                if isinstance(node, dict):
                    if node.get("kind") == "DATASTORE_RESPONSE" and isinstance(node.get("expected"), dict):
                        plan = node["expected"]
                        plan["retry"] = None
                        plan["nullEquivalences"] = [{"path": "$.data.repoConfigId", "reason": "本轮用户要求验证：此字段为空时允许省略，仅用于序列化兼容测试"}]
                        prepared = api(BASE + "/functions/prepare-verification", {"name": "verify.response@1", "arguments": {"plan": plan}})
                        assert prepared["state"] == "NOT_EXECUTED"
                        assert json.loads(prepared["check"]["expectedJson"])["nullEquivalences"] == plan["nullEquivalences"]
                        save(kind.lower() + "-prepared-tool", prepared)
                    for value in node.values():
                        patch(value)
                elif isinstance(node, list):
                    for value in node:
                        patch(value)

            patch(flow)
            for point in flow["testPoints"]:
                point["title"] = flow["name"]
                point["generatedFrom"] = None  # Manual policy test; not a new LLM generation.
            draft = api(BASE + "/flows", flow)
            accepted = api(BASE + "/flows/" + flow["flowId"] + "/" + str(draft["definition"]["revision"]) + "/decision", {"expectedHash": draft["hash"], "accept": True})
            scenario = api(BASE + "/scenarios", {"flowId": flow["flowId"], "flowRevision": accepted["definition"]["revision"], "testPointId": ir["testPointId"], "changeEvidenceRefs": []})
            copies[kind] = scenario["id"]
            save(kind.lower() + "-flow", accepted)
            save(kind.lower() + "-scenario", scenario)
        save("compatible-scenarios", copies)
        for kind in sources:
            prefix = "API_" if kind == "SQL" else "CACHE_"
            cases = [(False, "REFERENCE", "PASS", 0), (False, prefix + "MISSING_FIELD", "FAIL", 0),
                     (True, "REFERENCE", "PASS", 0), (True, prefix + "MISSING_FIELD", "PASS", 1),
                     (True, prefix + "OPTIONAL_VALUE", "FAIL", 0), (True, prefix + "NULL_VALUE", "FAIL", 0),
                     (True, prefix + "MISSING_STEP", "FAIL", 0)]
            for compatible, fault, expected, equivalent_count in cases:
                scenario = (copies if compatible else sources)[kind]
                ir = api(BASE + "/scenarios/" + scenario + "/ir")
                defaults = api(BASE + "/contexts/execution-defaults", {"scenarioId": scenario, "environment": "datastore-validation"})
                assert not defaults["warnings"], defaults["warnings"]
                profile = dict(services=defaults["services"], initialContext=defaults["initialContext"], secretEnvironmentNames={}, environment="datastore-validation")
                api(CACHE + "/__evaluation/control", {"fault": fault})
                before = api(CACHE + "/__evaluation/state")["backendCalls"]
                run = api(BASE + "/scenarios/" + scenario + "/runs", {"profile": profile, "timeoutSeconds": 90})
                deadline = time.monotonic() + 120
                while run["state"] in {"QUEUED", "RUNNING"} and time.monotonic() < deadline:
                    time.sleep(.3)
                    run = api(BASE + "/runs/" + run["id"])
                report = json.loads(run["reportJson"])
                label = f"{kind.lower()}-{'compatible' if compatible else 'strict'}-{fault.lower()}"
                save(label + "-run", run)
                save(label + "-report", report)
                samples = [s for s in report["samples"] if s["label"].startswith("verify:")]
                queries = [a for s in samples for a in (s.get("datastore") or {}).get("attempts", [])]
                equivalents = [c for s in samples for c in (s.get("checks") or []) if c["kind"] == "NULL_EQUIVALENT"]
                diffs = [c for s in samples for c in (s.get("checks") or []) if c["kind"] == "RESPONSE_DIFF"]
                http = [s for s in report["samples"] if s["label"].startswith("step:")]
                outcome = dict(kind=kind, compatible=compatible, fault=fault, expected=expected, verdict=run["verdict"], runId=run["id"], readCount=len(queries), httpCalls=len(http), equivalences=equivalents, diffPaths=[c["path"] for c in diffs])
                outcomes.append(outcome)
                save("summary", outcomes)
                print(json.dumps(outcome, ensure_ascii=False), flush=True)
                assert run["verdict"] == expected and report["executionComplete"]
                assert len(queries) == (2 if kind == "SQL" else 1) and len(http) == 1
                assert len(equivalents) == equivalent_count
                if equivalents:
                    assert equivalents[0]["path"] == "$.data.repoConfigId"
                    assert equivalents[0]["actualPresent"] != equivalents[0]["expectedPresent"]
                    assert equivalents[0]["actual"] is None and equivalents[0]["expected"] is None
                if expected == "FAIL":
                    assert diffs, "Failure must be detected by the datastore comparison"
                assert all(a["status"] == "RETURNED" and a["resultPresent"] and all(a[k]["captureStatus"] == "CAPTURED" and not a[k]["truncated"] for k in ("query", "result")) for a in queries)
                assert api(CACHE + "/__evaluation/state")["backendCalls"] - before == 1
                assert digest(api(BASE + "/scenarios/" + scenario + "/ir")) == digest(ir)
                assert api(UPSTREAM) == baseline
        for kind, scenario in sources.items():
            assert digest(api(BASE + "/scenarios/" + scenario + "/ir")) == digest(frozen[kind])
    finally:
        api(CACHE + "/__evaluation/control", {"fault": "REFERENCE"})
        api(CACHE + "/api/analysis/tasks/5")
        save("restored-cache", api(CACHE + "/__evaluation/state"))
        save("business-after", api(UPSTREAM))
        assert api(UPSTREAM) == baseline


if __name__ == "__main__":
    main()
