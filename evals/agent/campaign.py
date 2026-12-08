"""Capability trials: public-only input, frozen candidate, paired targets, full denominator."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import random
import time
import urllib.parse
import urllib.request

from .baselines import CONTEXT, strong_suite, weak_suite
from .corpus import PRIVATE, baseline, public_request, tasks
from .effectiveness import assess, suite_from_bundle
from .metrics import telemetry
from .oracles import Unverifiable
from .obligations import apply as verify_obligations
from .scoring import current, digest, read_json


def load_events(path):
    if not path:
        return []
    return [json.loads(line) for line in Path(path).read_text().splitlines() if line.strip()]


def attach_telemetry(result, events, trial_id):
    measured = telemetry(events, trial_id)
    result.setdefault("metrics", {}).update(measured)
    if measured["constraintViolations"]:
        result["status"] = "FAIL"
        result.setdefault("dimensions", []).append({"name": "constraints", "status": "FAIL",
            "detail": {"violations": measured["constraintViolations"], "source": "evaluator telemetry"}})


def limits(args):
    return {"maxRequestsPerCase": args.max_requests, "maxSecondsPerCase": args.max_seconds,
            "maxCases": args.max_cases, "generationTimeoutSeconds": args.timeout,
            "maxModelTokens": args.max_model_tokens, "maxAgentToolCalls": args.max_agent_tool_calls}


def enforce_usage_limits(result, args):
    m, missing, exceeded = result.get("metrics", {}), [], []
    for cap, value, name in ((args.max_model_tokens,
            m["inputTokens"] + m["outputTokens"] if m.get("inputTokens") is not None and m.get("outputTokens") is not None else None, "model tokens"),
            (args.max_agent_tool_calls, m.get("toolCalls"), "agent tool calls")):
        if cap is None:
            continue
        if value is None:
            missing.append(name + " budget cannot be independently verified")
        elif value > cap:
            exceeded.append(name + " budget exceeded")
    if missing or exceeded:
        status = "FAIL" if exceeded else "INCONCLUSIVE"
        result["dimensions"].append({"name": "generationBudget", "status": status, "detail": {"missing": missing, "exceeded": exceeded}})
        if result["status"] != "FAIL":
            result["status"] = status


def plan(args):
    from .run import selected
    chosen = selected(tasks(args.split), args.cases)
    trials = [{"id": t["id"] + f"-{i}", "taskId": t["id"], "artifact": f"candidates/{t['id']}-{i}.json"}
              for t in chosen for i in range(1, args.repeat + 1)]
    random.Random(args.seed).shuffle(trials)
    return chosen, trials


def export(args, data, out):
    from .run import write_json
    chosen, trials = plan(args)
    lookup = {t["id"]: t for t in chosen}
    write_json(out / "manifest.json", {"formatVersion": 2, "samples": trials})
    for trial in trials:
        write_json(out / "requests" / (trial["id"] + ".json"), public_request(lookup[trial["taskId"]], trial["id"], limits(args)))
    print(out / "manifest.json")
    return 0


def candidate_http(url, request, timeout):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme not in {"http", "https"} or not parsed.netloc or parsed.username or parsed.password:
        raise ValueError("adapter-url must be HTTP(S) without embedded credentials")
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *args, **kwargs):
            return None
    req = urllib.request.Request(url, data=json.dumps(request, ensure_ascii=False).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.build_opener(NoRedirect).open(req, timeout=timeout) as response:
        raw = response.read(5000001)
        if len(raw) > 5000000:
            raise ValueError("candidate exceeds capture limit")
        return json.loads(raw)


def candidate_native(args, request, save):
    from .run import Client, start_session, poll
    from .scoring import context_valid
    context = read_json(Path(args.context))
    if not context_valid(context):
        raise ValueError("native context needs a pinned repository, model and environment")
    # In capability mode the actual analyzed commit must not contain private evaluator code.
    verification = read_json(Path(args.verification))
    from .verification import verify_sources
    preflight = verify_sources({"scope": context["repository"], "testItems": [], "sources": []}, verification, {"track": "capability"})
    if preflight["detail"].get("failures") or preflight["detail"].get("missing") != ["no cited excerpt was independently verified"]:
        raise ValueError("native capability source isolation failed: " + str(preflight["detail"]))
    client = Client(args.native_api_url, timeout=min(30, args.timeout))
    bundle = {"formatVersion": 1, "caseId": request["task"]["id"], "context": context, "executions": []}
    def persist(session):
        bundle["generation"] = session
        save({"bundle": bundle})
    content = request["contract"]
    documents = [{"name": "public-api-contract.txt", "size": len(content), "content": content}]
    session = start_session(client, context, "Capability " + request["trialId"],
        request["task"]["goal"] + " 基于附带的公开接口契约生成可执行测试；只生成，不操作业务环境。",
        None, persist, documents=documents)
    bundle["generation"] = poll(client, session, args.timeout, 2, persist)
    turn, _ = current(bundle["generation"])
    if turn.get("state") != "READY" or turn.get("delivery", {}).get("state") != "COMPLETE":
        raise Unverifiable("native Agent did not complete test generation")
    return {"bundle": bundle}


def run(args, data, out):
    from .run import finish, write_json
    chosen, trials = plan(args)
    lookup = {t["id"]: t for t in chosen}
    manifest = None
    if args.manifest:
        manifest = read_json(Path(args.manifest))
        if manifest.get("formatVersion") != 2:
            raise ValueError("capability manifest needs formatVersion=2")
        records = manifest.get("samples", [])
        if len({r["id"] for r in records}) != len(records):
            raise ValueError("duplicate trial identity")
        expected = {r["id"]: r["taskId"] for r in trials}
        if any(expected.get(r["id"]) != r.get("taskId") for r in records):
            raise ValueError("manifest has unexpected task/trial identities; match --cases/--split/--repeat")
        manifest = {r["id"]: r for r in records}
    write_json(out / "manifest.json", {"formatVersion": 2, "samples": trials})
    experiment = {"protocolVersion": 2, "limits": limits(args), "seed": args.seed,
                  "planDigest": digest(trials), "fixtureDigest": hashlib.sha256((Path(__file__).parent / "sandbox.py").read_bytes()).hexdigest(),
                  "initialContext": CONTEXT, "split": args.split, "candidateFormat": "frozen-serial-http-v2"}
    if args.native_api_url:
        native_context = read_json(Path(args.context))
        experiment["nativeContext"] = {k: native_context[k] for k in ("repository", "environment")}
    events = load_events(args.telemetry)
    write_json(out / "telemetry.json", [e for e in events if e.get("trialId") in {t["id"] for t in trials}])
    results = []
    for trial in trials:
        task, trial_id = lookup[trial["taskId"]], trial["id"]
        request = public_request(task, trial_id, limits(args))
        write_json(out / "requests" / (trial_id + ".json"), request)
        file = out / trial["artifact"]
        def save(candidate):
            write_json(file, candidate)
        print("Evaluating", trial_id, flush=True)
        started = time.monotonic()
        generation_seconds = None
        try:
            if args.baseline:
                candidate = {"suite": baseline(task, args.baseline)}
                provenance = "HUMAN_AUTHORED_CALIBRATION"
            elif args.adapter_url:
                candidate = candidate_http(args.adapter_url, request, args.timeout)
                generation_seconds = time.monotonic() - started
                provenance = "LIVE_ADAPTER"
            elif args.native_api_url:
                candidate = candidate_native(args, request, save)
                generation_seconds = time.monotonic() - started
                provenance = "LIVE_NATIVE_GENERATION"
            else:
                if trial_id not in manifest:
                    raise Unverifiable("planned attempt has no candidate; retained in denominator")
                candidate = read_json(Path(args.manifest).resolve().parent / manifest[trial_id]["artifact"])
                provenance = "IMPORTED_CANDIDATE"
            save(candidate)
            suite = suite_from_bundle(candidate["bundle"]) if "bundle" in candidate else candidate["suite"]
            if len(suite.get("cases", [])) > args.max_cases:
                raise Unverifiable("candidate exceeds case budget")
            write_json(out / "frozen" / (trial_id + ".json"), suite)
            result = assess(suite, CONTEXT, fault_ids=PRIVATE[task["id"]][1],
                            max_requests=args.max_requests, max_seconds=args.max_seconds)
            verify_obligations(task, result)
            result["candidateOrigin"] = provenance
        except (OSError, ValueError, KeyError, TypeError) as error:
            if generation_seconds is None and (args.adapter_url or args.native_api_url):
                generation_seconds = time.monotonic() - started
            phase = "TIMEOUT" if isinstance(error, TimeoutError) else "TRANSPORT" if isinstance(error, OSError) else "CANDIDATE"
            result = {"status": "INCONCLUSIVE", "scope": "FAULT_DETECTION", "evidenceLevel": "ISOLATED_HTTP",
                "dimensions": [{"name": "collection", "status": "INCONCLUSIVE", "detail": {"kind": phase, "message": str(error)}}]}
        result.update({"id": trial_id, "taskId": task["id"], "family": task["family"], "split": task["split"],
                       "artifact": trial["artifact"], "experiment": experiment, "agentLabel": args.agent_label})
        result.setdefault("metrics", {}).update({"generationSeconds": generation_seconds, "evaluationSeconds": time.monotonic() - started})
        attach_telemetry(result, events, trial_id)
        enforce_usage_limits(result, args)
        write_json(out / "trials" / (trial_id + ".json"), result)
        results.append(result)
    return finish(out, "calibration" if args.baseline else "capability", data, results, experiment=experiment)


def effectiveness(args, data, out):
    from .run import finish, write_json
    suite = suite_from_bundle(read_json(Path(args.bundle))) if args.bundle else read_json(Path(args.suite))
    context = read_json(Path(args.context)) if args.context else CONTEXT
    write_json(out / "frozen-suite.json", suite)
    result = assess(suite, context, families=args.families.split(",") if args.families else None,
                    max_requests=args.max_requests, max_seconds=args.max_seconds)
    return finish(out, "effectiveness", data, [result])


def self_check(args, data, out):
    from .run import finish, write_json
    strong = assess(strong_suite(), CONTEXT)
    weak = assess(weak_suite(), CONTEXT)
    broken = assess(strong_suite(), CONTEXT, transport_failure_at=0)
    write_json(out / "calibration.json", {"strong": strong, "weak": weak, "transportFailure": broken})
    checks = {
        "strong-detects-all": strong["status"] == "PASS" and strong["metrics"]["detectedFaults"] == 22,
        "weak-is-distinguished": weak["metrics"]["referencePassRate"] == 1 and weak["metrics"]["detectedFaults"] < 22,
        "invalid-equivalent-excluded": strong["metrics"]["excludedFaults"] == 2,
        "transport-is-not-detection": broken["status"] == "INCONCLUSIVE" and broken["metrics"]["detectedFaults"] == 0,
    }
    results = [{"id": key, "status": "PASS" if passed else "FAIL", "evidenceLevel": "EVALUATOR_CALIBRATION", "dimensions": []}
               for key, passed in checks.items()]
    return finish(out, "self-check", data, results)
