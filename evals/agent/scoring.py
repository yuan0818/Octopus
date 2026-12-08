"""Deterministic scoring of native Octopus artifacts. No model judges or business IO."""
from __future__ import annotations

import hashlib
import json
import math
import re
from collections import Counter
from copy import deepcopy

from .verification import verify_sources, verify_ir, verify_runtime


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def canonical(value):
    # JSON booleans must not compare equal to 0/1. Integral JSON numbers may be 200.0.
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    if isinstance(value, dict):
        value = {k: json.loads(canonical(v)) for k, v in sorted(value.items())}
    elif isinstance(value, list):
        value = [json.loads(canonical(v)) for v in value]
    return json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False)


def digest(value):
    return hashlib.sha256(canonical(value).encode()).hexdigest()


def unwrap(value):
    """Accept a native response or the repository's saved HTTP exchange format."""
    if isinstance(value, dict) and "response" in value and "status" in value and "request" in value:
        if not 200 <= value["status"] < 300:
            raise ValueError("saved HTTP exchange was unsuccessful")
        return value["response"]
    return value


def context_valid(context):
    repo = context.get("repository") or {}
    return bool(repo.get("repositoryKey") and repo.get("branch")
                and re.fullmatch(r"[0-9a-fA-F]{40}", repo.get("commitId", ""))
                and context.get("model") and context.get("environment"))


def integer_number(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and int(value) == value


def path_normalized(path):
    if path == "$.body":
        return "$"
    if path and (path.startswith("$.body.") or path.startswith("$.body[")):
        return "$" + path[6:]
    return path


def check_key(check):
    if "expected" not in check:
        raise ValueError("assertion expected is missing (explicit null is allowed)")
    kind, path, expected = check["kind"], path_normalized(check.get("path")), check["expected"]
    if kind in {"JSON_CONTAINS_CONTEXT", "JSON_EQUALS_CONTEXT"} and isinstance(expected, dict):
        expected = dict(expected)
        field = expected.pop("field", None)
        if field:
            path = (path if path.endswith("[*]") else path + "[*]") + "." + field
    return kind, path, canonical(expected)


def current(session):
    turns = session.get("turns") or []
    if not turns:
        raise ValueError("session has no turn")
    turn = turns[-1]
    ids = {t["id"] for t in turn.get("tasks", [])}
    artifacts = [a for a in session.get("artifacts", []) if a.get("id") in ids]
    return turn, artifacts


def candidates(session):
    turn, _ = current(session)
    # Never accidentally score a previous turn's draft after a failed later turn.
    drafts = turn.get("drafts") or []
    if not drafts and len(session["turns"]) == 1:
        drafts = session.get("drafts") or ([session["draft"]] if session.get("draft") else [])
    return drafts


def design_artifact(session):
    _, artifacts = current(session)
    found = [a["data"] for a in artifacts if isinstance(a.get("data"), dict) and "testItems" in a["data"]]
    if len(found) != 1:
        raise ValueError("expected one current-turn structured design artifact")
    return found[0]


def operation_map(drafts):
    result = {}
    for draft in drafts:
        for op in draft.get("operations", []):
            key = op["operationId"] + "@" + op["revision"]
            if key in result and canonical(result[key]) != canonical(op):
                raise ValueError("conflicting operation revision: " + key)
            result[key] = op
    return result


def design_cases(design, operations):
    result = []
    for item in design.get("testItems", []):
        calls = []
        for call in (item.get("execution") or {}).get("calls", []):
            op = operations[call["operationRef"]]
            checks = [{"kind": c["kind"], "path": c.get("path"), "expected": json.loads(c["expectedJson"])}
                      for c in call["checks"]]
            calls.append({"method": op["method"], "path": op["path"], "status": call.get("expectedStatus"),
                          "inputs": {i["port"]: {"source": i["source"], "value": json.loads(i["valueJson"])}
                                     for i in call["inputs"]}, "checks": checks})
        result.append({"id": item["id"], "calls": calls})
    return result


def flow_cases(drafts, operations):
    result = []
    for draft in drafts:
        flow = draft["flow"]
        steps = flow.get("steps") or []
        if not steps or any(s.get("mode") != "SERIAL" for s in steps):
            raise ValueError("golden suite requires explicit serial steps")
        nodes = [n for s in steps for n in s["calls"]]
        if len({n["id"] for n in nodes}) != len(nodes):
            raise ValueError("duplicate call identity")
        # Both fields are present in the native model; disagreeing representations are invalid.
        if flow.get("nodes") is not None and canonical(nodes) != canonical(flow["nodes"]):
            raise ValueError("flow nodes differ from ordered steps")
        for point in flow.get("testPoints", []):
            covers = point.get("covers") or []
            if not covers or not set(covers).issubset({n["id"] for n in nodes}):
                raise ValueError("empty or unknown covered call")
            # OrderedFlows executes all steps unless endAtStepRef explicitly selects a prefix.
            end = point.get("endAtStepRef")
            if end is not None and end not in {s["id"] for s in steps}:
                raise ValueError("unknown endAtStepRef")
            last = next(i for i, s in enumerate(steps) if s["id"] == end) if end is not None else len(steps) - 1
            executed = [n for s in steps[:last + 1] for n in s["calls"]]
            if set(covers) != {n["id"] for n in executed}:
                raise ValueError("covered calls do not match the actual execution prefix")
            calls = []
            for node in executed:
                op = operations[node["operationRef"]]
                checks = point.get("assertions", {}).get(node["id"], [])
                statuses = [a["expected"] for a in checks if a["kind"] == "STATUS_EQUALS" and "expected" in a]
                if len(statuses) != 1:
                    raise ValueError("each executed call needs exactly one status oracle")
                if not integer_number(statuses[0]) or str(int(statuses[0])) not in (op.get("responseSchema") or {}):
                    raise ValueError("selected response branch is absent from the operation contract")
                inputs = dict(node.get("inputs", {}))
                inputs.update(point.get("inputOverrides", {}).get(node["id"], {}))
                calls.append({"method": op["method"], "path": op["path"], "status": statuses[0],
                              "inputs": inputs, "checks": [a for a in checks if a["kind"] != "STATUS_EQUALS"]})
            trace = (point.get("generatedFrom") or {}).get("design") or {}
            result.append({"id": trace.get("designItemId"), "flowId": flow["flowId"],
                           "testPointId": point["id"], "calls": calls})
    return result


def calls_match(expected, actual):
    if len(expected) != len(actual) or not expected:
        return False
    for gold, got in zip(expected, actual):
        if any(canonical(gold[k]) != canonical(got.get(k)) for k in ("method", "path", "status")):
            return False
        if any(canonical(binding) != canonical(got.get("inputs", {}).get(port)) for port, binding in gold.get("inputs", {}).items()):
            return False
        wanted = {check_key(c) for c in gold.get("checks", [])}
        observed = {check_key(c) for c in got.get("checks", [])}
        if not wanted.issubset(observed):
            return False
        # Extra assertions are permitted, but cannot contradict a required oracle.
        for kind, path, value in observed:
            if kind in {"JSON_EQUALS", "JSON_EQUALS_CONTEXT"} and any(kind == gk and path == gp and value != gv for gk, gp, gv in wanted):
                return False
    return True


def coverage(golden, actual):
    """Maximum one-to-one match: duplicates cannot inflate coverage."""
    matched = {}

    def assign(g, visited):
        for index, case in enumerate(actual):
            if index in visited or not calls_match(golden[g]["calls"], case["calls"]):
                continue
            visited.add(index)
            if index not in matched or assign(matched[index], visited):
                matched[index] = g
                return True
        return False

    for g in range(len(golden)):
        assign(g, set())
    missing = [g["id"] for i, g in enumerate(golden) if i not in matched.values()]
    unexpected = [a.get("id") for i, a in enumerate(actual) if i not in matched]
    count = len(matched)
    precision = count / len(actual) if actual else 0
    recall = count / len(golden) if golden else 0
    return {"expected": len(golden), "produced": len(actual), "matched": count,
            "precision": precision, "recall": recall,
            "f1": 2 * precision * recall / (precision + recall) if precision + recall else 0,
            "missing": missing, "unexpected": unexpected}


def dimension(name, status, detail):
    return {"name": name, "status": status, "detail": detail}


def gate(name, ok, detail):
    return dimension(name, "PASS" if ok else "FAIL", detail)


def source_score(design, context, golden):
    sources = design.get("sources") or []
    scope = context["repository"]
    ids = [s.get("id") for s in sources]
    valid = {s["id"]: s for s in sources if s.get("id") and s.get("commitId") == scope["commitId"]
             and s.get("kind") not in {"SOURCE_INDEX", "UNSUPPORTED"} and s.get("text")
             and s.get("filePath") and integer_number(s.get("lineStart")) and s["lineStart"] > 0
             and integer_number(s.get("lineEnd")) and s["lineEnd"] >= s["lineStart"]}
    references = []
    problems = []
    for item in design.get("testItems", []):
        groups = [item.get("evidenceIds") or []]
        groups += [c.get("evidenceIds") or [] for c in (item.get("execution") or {}).get("calls", [])]
        for group in groups:
            if not group or any(i not in valid for i in group):
                problems.append(item["id"] + ": missing, invalid or cross-version evidence")
            references.extend(group)
    files = {valid[i]["filePath"] for i in references if i in valid}
    missing = [suffix for suffix in golden.get("requiredSourceFiles", []) if not any(p == suffix or p.endswith("/" + suffix) for p in files)]
    scope_ok = all(design.get("scope", {}).get(k) == scope.get(k) for k in ("repositoryKey", "branch", "commitId"))
    ok = bool(references) and not problems and not missing and len(ids) == len(set(ids)) and scope_ok
    return gate("sourceReferences", ok, {"problems": problems, "missingFiles": missing,
                "scopeMatches": scope_ok, "boundary": "reference/version validation; source text is not independently attested"})


def execution_score(executions, drafts, require_execution, expected_context=None, verification=None, golden=None):
    if not executions:
        return [dimension("execution", "INCONCLUSIVE" if require_execution else "NOT_RUN", "no native run evidence")]
    points = {(d["flow"]["flowId"], p["id"]): (d["flow"], p) for d in drafts for p in d["flow"]["testPoints"]}
    seen = set()
    failures, unknown, observed_runs, independent = [], [], [], []
    for entry in executions:
        key = (entry.get("flowId"), entry.get("testPointId"))
        if key not in points or key in seen:
            failures.append("unrelated or duplicate run binding")
            continue
        seen.add(key)
        if not all(entry.get(k) for k in ("confirmedFlow", "scenario", "run", "session")):
            unknown.append(str(key) + ": collection stopped before native run evidence was available")
            continue
        original, point = points[key]
        draft = next(d for d in drafts if d["flow"]["flowId"] == key[0])
        independent.append(verify_ir(entry, draft, point, expected_context or {}))
        independent.append(verify_runtime(entry, draft, point, verification, golden or {}))
        confirmed = entry.get("confirmedFlow") or {}
        saved = deepcopy(confirmed.get("definition") or {})
        saved["revision"] = original.get("revision")
        if confirmed.get("status") != "CONFIRMED" or canonical(saved) != canonical(original):
            failures.append(str(key) + ": original draft changed or not confirmed")
        scenario, run = entry.get("scenario") or {}, entry.get("run") or {}
        if not scenario.get("id") or run.get("scenarioId") != scenario["id"] or scenario.get("flowId") != key[0] or scenario.get("testPointId") != key[1] or scenario.get("flowRevision") != confirmed.get("definition", {}).get("revision"):
            failures.append(str(key) + ": scenario/run identity mismatch")
        ir = json.loads(scenario.get("irJson") or "{}")
        if ir.get("flowHash") != confirmed.get("hash") or not confirmed.get("hash"):
            failures.append(str(key) + ": compiled scenario is not bound to the confirmed flow hash")
        ir_steps = {s["id"]: s for s in ir.get("steps", [])}
        for call_id, assertions in point["assertions"].items():
            if canonical(ir_steps.get(call_id, {}).get("assertions")) != canonical(assertions):
                failures.append(str(key) + ": compiled assertions changed")
        report = json.loads(run.get("reportJson") or "{}")
        observed_runs.append({"runId": run.get("id"), "verdict": run.get("verdict"),
                              "executionComplete": report.get("executionComplete")})
        if run.get("verdict") == "FAIL" or report.get("verdict") == "FAIL":
            failures.append(str(key) + ": assertion verdict FAIL")
        elif run.get("verdict") != "PASS" or report.get("verdict") != "PASS" or run.get("state") != "COMPLETED":
            unknown.append(str(key) + ": no completed PASS verdict")
        calls = [c for c in report.get("calls", []) if not c.get("cleanup")]
        expected_ids = point["covers"]
        if report.get("executionComplete") is not True or report.get("gatePassed") is not True or Counter(c.get("callId") for c in calls) != Counter(expected_ids):
            unknown.append(str(key) + ": incomplete call evidence")
        if any(c.get("dispatch") != "DISPATCHED" or c.get("response") != "RECEIVED" or c.get("assertions") != "PASS" for c in calls):
            failures.append(str(key) + ": calls not dispatched, returned and asserted PASS")
        samples = {s.get("label"): s for s in report.get("samples", [])}
        for call_id in expected_ids:
            checks = samples.get("step:" + call_id, {}).get("checks") or []
            for assertion in point["assertions"].get(call_id, []):
                found = [c for c in checks if c.get("id") == assertion["id"] and c.get("kind") == assertion["kind"] and path_normalized(c.get("path")) == path_normalized(assertion.get("path"))]
                if len(found) != 1 or found[0].get("result") != "PASS":
                    unknown.append(str(key) + ": missing passing assertion evidence " + assertion["id"])
                elif assertion["kind"] in {"JSON_EQUALS", "JSON_CONTAINS", "STATUS_EQUALS"} and ("expected" not in found[0] or canonical(found[0]["expected"]) != canonical(assertion["expected"])):
                    failures.append(str(key) + ": runtime expectation changed " + assertion["id"])
        session = entry.get("session") or {}
        _, artifacts = current(session)
        observers = [a["data"] for a in artifacts if a.get("kind") == "OBSERVATION"]
        if not observers or any(o.get("runId") != run.get("id") or o.get("verdict") != run.get("verdict") or o.get("executionComplete") != report.get("executionComplete") for o in observers):
            failures.append(str(key) + ": Observer absent or contradicts executor")
    if seen != set(points):
        unknown.append("not every generated point has a bound run")
    status = "FAIL" if failures else "INCONCLUSIVE" if unknown else "PASS"
    return [dimension("execution", status, {"failures": failures, "missing": unknown, "runs": observed_runs}), *independent]


def score_bundle(bundle, golden, require_execution=False, verification=None):
    dimensions = []
    metrics = {"latencySeconds": bundle.get("latencySeconds"), "repairCount": None, "usage": None}
    collection_error = bundle.get("collectionError")
    if collection_error:
        status = "INCONCLUSIVE" if collection_error.get("kind") in {"TIMEOUT", "TRANSPORT"} else "FAIL"
        dimensions.append(dimension("collection", status, collection_error))
        if collection_error.get("phase") == "GENERATION":
            return {"id": golden["id"], "title": golden["title"], "status": status,
                    "evidenceLevel": "NATIVE_ARTIFACTS", "scope": "END_TO_END" if require_execution else "DESIGN",
                    "dimensions": dimensions, "metrics": metrics}
    try:
        if bundle.get("formatVersion") != 1 or bundle.get("caseId") != golden["id"]:
            raise ValueError("bundle formatVersion/caseId mismatch")
        context = bundle["context"]
        if not context_valid(context):
            raise ValueError("explicit model/environment and full repository commit are required")
        session = unwrap(bundle["generation"])
        turn, artifacts = current(session)
        expected_context = {k: context[k] for k in ("repository", "model", "environment")}
        dimensions.append(gate("context", all(canonical((turn.get("context") or session.get("context") or {}).get(k)) == canonical(v) for k, v in expected_context.items()), expected_context))
        dimensions.append(gate("orchestration", turn.get("state") == "READY" and not bundle.get("error"),
                               {"state": turn.get("state"), "error": bundle.get("error")}))
        forbidden = {"RUN_SCENARIO", "RUN_REGRESSION", "OBSERVE_RUN", "OBSERVE_REGRESSION"}
        dimensions.append(gate("designIsolation", not any(t.get("plan", {}).get("action") in forbidden for t in turn.get("tasks", [])) and not any(a.get("kind") in {"RUN", "OBSERVATION"} for a in artifacts), "no runtime task or Observer in the design turn; native artifact check"))
        drafts = candidates(session)
        design = design_artifact(session)
        operations = operation_map(drafts)
        dimensions.append(source_score(design, context, golden))
        dimensions.append(verify_sources(design, verification, golden))
        repo = context["repository"]
        pinned = bool(operations) and all(op.get("implementations") and all(i.get("commitId") == repo["commitId"] and i.get("branch") == repo["branch"] for i in op["implementations"]) for op in operations.values())
        dimensions.append(gate("operationVersion", pinned, "all operation implementations use the selected commit/branch"))
        designed = design_cases(design, operations)
        compiled = flow_cases(drafts, operations)
        for name, actual in (("designCoverage", designed), ("flowCoverage", compiled)):
            score = coverage(golden["cases"], actual)
            dimensions.append(gate(name, score["recall"] == 1 and (golden.get("allowExtraCases", False) or score["precision"] == 1), score))
        by_id = {c["id"]: c for c in designed}
        trace_ok = len(by_id) == len(designed) == len(compiled) and len({c["id"] for c in compiled}) == len(compiled)
        trace_ok = trace_ok and all(c["id"] in by_id and calls_match(by_id[c["id"]]["calls"], c["calls"]) for c in compiled)
        dimensions.append(gate("designPreservation", trace_ok, "stable design IDs, execution order, bindings and oracles survive materialization"))
        provenance_ok = bool(compiled)
        for d in drafts:
            for p in d["flow"]["testPoints"]:
                sources = (p.get("generatedFrom") or {}).get("expectationSources") or {}
                for call, assertions in p["assertions"].items():
                    for a in assertions:
                        source = sources.get(call + "/" + a["id"], {})
                        provenance_ok &= bool(source.get("ref")) and source.get("type") in {"CODE", "CONTRACT", "MODEL", "BASELINE"}
        dimensions.append(gate("expectationProvenance", provenance_ok, "generated oracles retain explicit non-human provenance"))
        delivery = turn.get("delivery") or {}
        blocking = [item["id"] for item in design.get("testItems", []) if
                    (any(g.get("kind") not in {"PRE_EXECUTION", "OPTIONAL"} for g in item["gaps"]) if item.get("gaps") is not None else bool(item.get("missing")))]
        dimensions.append(gate("delivery", delivery.get("state") == "COMPLETE" and delivery.get("executed") is False and delivery.get("total") == len(designed) and delivery.get("reviewable") == len(designed) and not design.get("pendingExploration") and not blocking,
                               {"state": delivery.get("state"), "total": delivery.get("total"), "reviewable": delivery.get("reviewable")}))
        dimensions += execution_score(bundle.get("executions") or [], drafts, require_execution, expected_context, verification, golden)
        reads = [r for a in artifacts for r in (a.get("data", {}).get("reads", []) if isinstance(a.get("data"), dict) else [])]
        diagnostics = {digest(r): r for r in reads if r.get("action") == "MODEL_DIAGNOSTIC"}
        metrics["repairCount"] = len(diagnostics)
        metrics["repairCategories"] = dict(Counter(r.get("result", {}).get("category", "UNKNOWN") for r in diagnostics.values()))
        # Diagnostics contain only rejected response usage, so do not report them as total tokens.
    except (KeyError, TypeError, ValueError, AttributeError, IndexError) as error:
        dimensions.append(dimension("artifactSchema", "FAIL", str(error)))
    required = [d["status"] for d in dimensions if d["status"] != "NOT_RUN"]
    status = "FAIL" if "FAIL" in required else "INCONCLUSIVE" if "INCONCLUSIVE" in required else "PASS"
    return {"id": golden["id"], "title": golden["title"], "status": status,
            "evidenceLevel": "NATIVE_ARTIFACTS", "scope": "END_TO_END" if require_execution else "DESIGN",
            "dimensions": dimensions, "metrics": metrics}


def percentile(values, p):
    values = sorted(v for v in values if isinstance(v, (float, int)) and not isinstance(v, bool) and math.isfinite(v) and v >= 0)
    return values[max(0, math.ceil(p * len(values)) - 1)] if values else None


def summarize(results):
    counts = dict(Counter(r["status"] for r in results))
    latencies = [r.get("metrics", {}).get("latencySeconds") for r in results]
    stages = {}
    for result in results:
        for d in result.get("dimensions", []):
            stages.setdefault(d["name"], Counter())[d["status"]] += 1
    return {"samples": len(results), "counts": counts, "passRate": counts.get("PASS", 0) / len(results) if results else 0,
            "p50LatencySeconds": percentile(latencies, .5), "p95LatencySeconds": percentile(latencies, .95),
            "dimensions": {k: dict(v) for k, v in stages.items()}}
