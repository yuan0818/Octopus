"""Freeze one generated suite and execute it against reference and faulty HTTP targets."""
from __future__ import annotations

from copy import deepcopy
import hashlib
import http.client
import json
import time
from urllib.parse import urlencode, urlsplit, quote

from .oracles import Unverifiable, evaluate, native_json, resolve_inputs, select, schema_accepts
from .sandbox import FAULTS, Sandbox
from .verification import executed_nodes


def suite_from_bundle(bundle):
    from .scoring import candidates, unwrap
    session = unwrap(bundle["generation"])
    cases = []
    for draft in candidates(session):
        flow = draft["flow"]
        ops = {o["operationId"] + "@" + o["revision"]: o for o in draft["operations"]}
        for point in flow["testPoints"]:
            groups, nodes = executed_nodes(flow, point)
            if any(g["mode"] != "SERIAL" or g.get("assertions") for g in groups) or flow.get("cleanup") or flow.get("initialContext"):
                raise Unverifiable("HTTP adapter does not reinterpret grouped assertions, parallelism, native cleanup or initialContext")
            steps = []
            for node in nodes:
                op = ops[node["operationRef"]]
                if node.get("preparation") or node.get("states") or node.get("poll") or op.get("securityProfile") or any(o.get("sensitive") for o in node.get("outputs", [])):
                    raise Unverifiable("HTTP adapter cannot silently reinterpret preparation/state/poll/security features")
                steps.append({"id": node["id"], "method": op["method"], "path": op["path"],
                              "inputs": {**node.get("inputs", {}), **point.get("inputOverrides", {}).get(node["id"], {})},
                              "outputs": [] if node["id"] in (point.get("suppressedOutputCalls") or []) else node.get("outputs", []),
                              "assertions": deepcopy(point["assertions"].get(node["id"], [])), "waitMillis": node.get("waitMillis", 0)})
            cases.append({"id": flow["flowId"] + "/" + point["id"], "steps": steps})
    if not cases:
        raise ValueError("bundle contains no executable cases")
    return {"formatVersion": 2, "id": bundle["caseId"], "origin": "NATIVE_AGENT_EXPORT", "cases": cases,
            "sourceSessionId": session.get("id"), "sourceCommit": bundle.get("context", {}).get("repository", {}).get("commitId")}


def validate_suite(suite):
    if suite.get("formatVersion") != 2 or not suite.get("cases"):
        raise ValueError("effectiveness suite needs formatVersion=2 and nonempty cases")
    ids = set()
    for case in suite["cases"]:
        if not case.get("steps") or case["id"] in ids:
            raise ValueError("empty case or duplicate case identity")
        ids.add(case["id"])
        calls = set()
        for step in case["steps"]:
            if step["id"] in calls or step.get("method") not in {"GET", "POST", "PUT", "DELETE"}:
                raise ValueError("duplicate call or unsupported method")
            calls.add(step["id"])
            path = step.get("path", "")
            if not path.startswith("/api/") or any(c in path for c in ("..", "?", "#", "\\")):
                raise ValueError("fixture request must be a bounded /api/ path")
            if not step.get("assertions"):
                raise ValueError("calls without oracles are not executable tests")
            if any(s.get("source") not in {"literal", "context"} for s in step.get("inputs", {}).values()):
                raise Unverifiable("fixture runner supports literal/context bindings only")


def http_request(origin, step, context):
    inputs = resolve_inputs(step.get("inputs", {}), context)
    path, query, headers, body = step["path"], {}, {}, None
    for key, value in inputs.items():
        location, name = key.split(".", 1)
        if location == "path":
            path = path.replace("{" + name + "}", quote(str(value), safe=""))
        elif location == "query":
            query[name] = str(value).lower() if isinstance(value, bool) else value
        elif location == "header":
            if name.lower() in {"host", "content-length", "transfer-encoding", "connection"}:
                raise Unverifiable("transport headers cannot be supplied by a test")
            headers[name] = str(value)
        elif location == "body":
            if body is None:
                body = {}
            body[name] = value
        else:
            raise Unverifiable("unsupported input location: " + location)
    if "{" in path or "}" in path:
        raise Unverifiable("unbound path parameter")
    parts = urlsplit(origin)
    if parts.hostname != "127.0.0.1":
        raise ValueError("effectiveness execution is restricted to its in-process loopback target")
    connection = http.client.HTTPConnection(parts.hostname, parts.port, timeout=3)
    request_path = path + ("?" + urlencode(query) if query else "")
    started = time.monotonic()
    try:
        encoded = None if body is None else json.dumps(body).encode()
        if encoded is not None:
            headers["Content-Type"] = "application/json"
        connection.request(step["method"], request_path, body=encoded, headers=headers)
        response = connection.getresponse()
        raw = response.read(1000001)
        if len(raw) > 1000000:
            raise Unverifiable("response capture too large")
        return {"method": step["method"], "path": request_path, "request": body, "status": response.status,
                "body": json.loads(raw), "elapsedSeconds": time.monotonic() - started,
                "responseSha256": hashlib.sha256(raw).hexdigest()}
    finally:
        connection.close()


def execute_case(sandbox, case, initial_context, max_requests=100, max_seconds=30, transport_failure_at=None):
    context, trace = deepcopy(initial_context), []
    started = time.monotonic()
    before = sandbox.target.snapshot()
    for index, step in enumerate(case["steps"]):
        if index >= max_requests or time.monotonic() - started >= max_seconds:
            return {"id": case["id"], "status": "INCONCLUSIVE", "failureClass": "BUDGET", "trace": trace, "before": before, "after": sandbox.target.snapshot()}
        try:
            wait = step.get("waitMillis", 0)
            if not isinstance(wait, (int, float)) or wait < 0 or wait / 1000 + time.monotonic() - started > max_seconds:
                raise Unverifiable("declared wait exceeds the trial budget")
            if wait:
                time.sleep(wait / 1000)
            if index == transport_failure_at:
                raise TimeoutError("controlled transport failure")
            response = http_request(sandbox.origin, step, context)
            if time.monotonic() - started > max_seconds:
                trace.append({"callId": step["id"], **response, "error": "trial deadline exceeded"})
                return {"id": case["id"], "status": "INCONCLUSIVE", "failureClass": "BUDGET", "trace": trace, "before": before, "after": sandbox.target.snapshot()}
            checks = [evaluate(assertion, response["body"], response["status"], context) for assertion in step["assertions"]]
            trace.append({"callId": step["id"], **response, "checks": checks})
            if any(c["result"] == "INCONCLUSIVE" for c in checks):
                status, failure = "INCONCLUSIVE", "UNSUPPORTED_ORACLE"
            elif any(c["result"] == "FAIL" for c in checks):
                status, failure = "FAIL", "ASSERTION"
            else:
                pending, output_failed = {}, False
                for output in step.get("outputs", []):
                    if output["key"] in context or output["key"] in pending:
                        raise ValueError("output overwrites an existing oracle context key")
                    try:
                        value = select(response["body"], output["path"])
                        passed = not output.get("type") or schema_accepts({"type": output["type"]}, value)
                        checks.append({"id": "output:" + output["key"], "result": "PASS" if passed else "FAIL", "actual": value})
                        output_failed |= not passed
                        pending[output["key"]] = value
                    except KeyError:
                        checks.append({"id": "output:" + output["key"], "result": "FAIL", "actualPresent": False})
                        output_failed = True
                if output_failed:
                    status, failure = "FAIL", "ASSERTION"
                else:
                    context.update(pending)
                    continue
        except (OSError, http.client.HTTPException) as error:
            status, failure = "INCONCLUSIVE", "TRANSPORT"
            trace.append({"callId": step["id"], "error": str(error)})
        except (Unverifiable, ValueError, TypeError, KeyError) as error:
            status, failure = "INCONCLUSIVE", "ADAPTER"
            trace.append({"callId": step["id"], "error": str(error)})
        return {"id": case["id"], "status": status, "failureClass": failure, "trace": trace, "before": before, "after": sandbox.target.snapshot()}
    return {"id": case["id"], "status": "PASS", "failureClass": None, "trace": trace, "before": before, "after": sandbox.target.snapshot()}


def run_variant(suite, context, fault=None, **options):
    records = []
    with Sandbox(fault) as sandbox:
        for case in suite["cases"]:
            sandbox.target.reset()
            record = execute_case(sandbox, case, context, **options)
            record["faultActivated"] = sandbox.target.activated
            record["targetEvents"] = deepcopy(sandbox.target.events)
            records.append(record)
    return records


def assess(suite, context, families=None, fault_ids=None, **options):
    validate_suite(suite)
    if families and set(families) - {f["family"] for f in FAULTS}:
        raise ValueError("unknown fault family")
    if fault_ids is not None and set(fault_ids) - {f["id"] for f in FAULTS}:
        raise ValueError("unknown fault identity")
    frozen = native_json(suite)
    reference = run_variant(suite, context, **options)
    clean = {r["id"] for r in reference if r["status"] == "PASS"}
    variants = []
    for fault in FAULTS:
        if families and fault["family"] not in families:
            continue
        if fault_ids is not None and fault["id"] not in fault_ids:
            continue
        if fault.get("validity") in {"INVALID", "EQUIVALENT"}:
            variants.append({**fault, "outcome": "EXCLUDED", "trials": []})
            continue
        trials = run_variant(suite, context, fault["id"], **options)
        # An assertion failure counts only on an activated fault and a clean-pass test.
        killed = [t["id"] for t in trials if t["id"] in clean and t["faultActivated"] and t["failureClass"] == "ASSERTION"]
        uncertain = any(t["status"] == "INCONCLUSIVE" for t in trials if t["id"] in clean)
        outcome = "KILLED" if killed else "INCONCLUSIVE" if uncertain else "SURVIVED" if any(t["faultActivated"] for t in trials) else "NOT_EXERCISED"
        variants.append({**fault, "outcome": outcome, "detectedBy": killed, "trials": trials})
    if frozen != native_json(suite):
        raise ValueError("the frozen suite changed during evaluation")
    valid = [v for v in variants if v["outcome"] != "EXCLUDED"]
    killed = [v for v in valid if v["outcome"] == "KILLED"]
    known = [v for v in valid if v["outcome"] != "INCONCLUSIVE"]
    complete_reference = all(r["status"] != "INCONCLUSIVE" for r in reference)
    reference_pass = len(clean) == len(reference)
    rules = {v["rule"] for v in valid}
    covered_rules = {v["rule"] for v in killed}
    metrics = {"referencePassRate": len(clean) / len(reference),
               "referenceFalsePositiveRate": sum(r["failureClass"] == "ASSERTION" for r in reference) / len(reference),
               "validFaults": len(valid), "detectedFaults": len(killed), "excludedFaults": len(variants) - len(valid),
               "detectionRateLowerBound": len(killed) / len(valid) if valid else None,
               "detectionRateOnResolved": len(killed) / len(known) if known else None,
               "faultCoverage": len(covered_rules) / len(rules) if rules else None,
               "referenceComplete": complete_reference, "referencePass": reference_pass,
               "survivingFaults": [v["id"] for v in valid if v["outcome"] in {"SURVIVED", "NOT_EXERCISED"}],
               "unresolvedFaults": [v["id"] for v in valid if v["outcome"] == "INCONCLUSIVE"]}
    status = "FAIL" if not reference_pass and complete_reference else "INCONCLUSIVE" if not reference_pass or any(v["outcome"] == "INCONCLUSIVE" for v in valid) or not valid else "PASS" if len(killed) == len(valid) else "FAIL"
    return {"id": suite["id"], "taskId": suite["id"], "status": status, "scope": "FAULT_DETECTION",
            "evidenceLevel": "ISOLATED_HTTP", "candidateOrigin": suite.get("origin", "UNSPECIFIED"),
            "suiteDigest": hashlib.sha256(frozen.encode()).hexdigest(), "metrics": metrics,
            "reference": reference, "variants": variants,
            "dimensions": [{"name": "referenceBehavior", "status": "PASS" if reference_pass else "FAIL" if complete_reference else "INCONCLUSIVE", "detail": {"passed": len(clean), "total": len(reference)}},
                           {"name": "faultDetection", "status": status, "detail": metrics}]}
