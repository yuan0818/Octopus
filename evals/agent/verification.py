"""Independent Git, compilation and raw response verification for native exports."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
from urllib.parse import parse_qs, unquote, urlsplit

from .oracles import Unverifiable, equal, evaluate, outcome_rule, resolve_inputs, select, schema_accepts


def result(name, failures, missing, **details):
    return {"name": name, "status": "FAIL" if failures else "INCONCLUSIVE" if missing else "PASS",
            "detail": {"failures": failures, "missing": missing, **details}}


def verify_sources(design, verification, golden):
    failures, missing, verified = [], [], {}
    root = verification.get("sourceRoot") if verification else None
    if not root:
        return result("sourceAttestation", [], ["supply evaluator-owned sourceRoot; artifact text is not proof"])
    root = Path(root).resolve()
    commit = (design.get("scope") or {}).get("commitId", "")
    if not re.fullmatch("[0-9a-f]{40}", commit):
        return result("sourceAttestation", ["source commit is not a full immutable hash"], [])
    def git(*args):
        process = subprocess.run(["git", "-C", str(root), *args], capture_output=True, timeout=20)
        if process.returncode:
            raise Unverifiable("Git object unavailable")
        return process.stdout
    try:
        if git("rev-parse", "--show-toplevel").decode().strip() != str(root):
            raise ValueError("sourceRoot must be the repository root")
        if git("rev-parse", "--verify", commit + "^{commit}").decode().strip() != commit:
            raise ValueError("source commit mismatch")
        files = set(git("ls-tree", "-r", "--name-only", commit).decode().splitlines())
        excluded = ["evals/agent/", *(verification.get("forbiddenPaths") or [])]
        exposed = [p for p in files if any(p.startswith(prefix) for prefix in excluded)]
        if golden.get("track") == "capability" and exposed:
            failures.append("held-out answer files are visible in the analyzed commit")
        source_cache = {}
        cited = {eid for item in design.get("testItems", []) for group in [item.get("evidenceIds", []),
                 *[c.get("evidenceIds", []) for c in (item.get("execution") or {}).get("calls", [])]] for eid in group}
        for source in design.get("sources", []):
            if source.get("id") not in cited:
                continue
            raw_path = source.get("filePath", "")
            path = PurePosixPath(raw_path)
            if path.is_absolute():
                # Absolute paths are accepted only with the evaluator's explicit original checkout prefix.
                original = verification.get("sourcePrefix", str(root))
                try:
                    path = path.relative_to(PurePosixPath(original))
                except ValueError:
                    failures.append(source["id"] + ": source path is outside the pinned repository")
                    continue
            name = str(path)
            if ".." in path.parts or name not in files or source.get("commitId") != commit:
                failures.append(source["id"] + ": invalid source path/version")
                continue
            mode = git("ls-tree", commit, "--", name).decode().split()[0]
            if mode not in {"100644", "100755"}:
                failures.append(source["id"] + ": source must be a regular Git blob")
                continue
            if name not in source_cache:
                source_cache[name] = git("show", commit + ":" + name).decode("utf-8").splitlines()
            lines = source_cache[name]
            start, end = source.get("lineStart"), source.get("lineEnd")
            if any(isinstance(v, bool) or not isinstance(v, (int, float)) or v != int(v) for v in (start, end)) or not 1 <= start <= end <= len(lines):
                failures.append(source["id"] + ": source coordinates are out of bounds")
                continue
            expected = "\n".join(lines[int(start) - 1:int(end)]).rstrip("\n")
            actual = source.get("text", "").replace("\r\n", "\n").rstrip("\n")
            if source.get("truncated") or source.get("redacted"):
                missing.append(source["id"] + ": excerpt is truncated or redacted")
            elif expected != actual:
                failures.append(source["id"] + ": excerpt differs from the pinned Git blob")
            else:
                verified[source["id"]] = {"path": name, "text": expected, "sha256": hashlib.sha256(expected.encode()).hexdigest()}
        rules = []
        for rule in golden.get("evidenceRules", []):
            matched = [eid for eid, evidence in verified.items() if evidence["path"].endswith("/" + rule["file"]) or evidence["path"] == rule["file"]]
            supported = bool(matched) and all(any(anchor in verified[eid]["text"] for eid in matched) for anchor in rule.get("anchors", []))
            rules.append({"id": rule["id"], "supported": supported})
            if not supported:
                failures.append(rule["id"] + ": independently specified behavior evidence is absent")
        if not verified:
            missing.append("no cited excerpt was independently verified")
        return result("sourceAttestation", failures, missing, verified={k: {f: v for f, v in e.items() if f != "text"} for k, e in verified.items()},
                      behaviorRules=rules, boundary="exact Git excerpts and explicit rule anchors; unrestricted prose claims still require review")
    except (Unverifiable, OSError, subprocess.TimeoutExpired, UnicodeError) as error:
        return result("sourceAttestation", failures, missing + [str(error)])
    except (ValueError, IndexError) as error:
        return result("sourceAttestation", failures + [str(error)], missing)


def executed_nodes(flow, point):
    steps = flow.get("steps") or []
    end = point.get("endAtStepRef")
    if end is not None:
        indexes = [i for i, step in enumerate(steps) if step["id"] == end]
        if len(indexes) != 1:
            raise ValueError("invalid execution prefix")
        steps = steps[:indexes[0] + 1]
    return steps, [node for step in steps for node in step["calls"]]


def verify_ir(entry, draft, point, expected_context):
    failures, missing = [], []
    try:
        scenario, confirmed = entry["scenario"], entry["confirmedFlow"]
        ir = json.loads(scenario["irJson"])
        flow = confirmed["definition"]
        # irJson is the canonical UTF-8 persisted by the native scenario service.
        if scenario.get("irHash") != hashlib.sha256(scenario["irJson"].encode()).hexdigest():
            failures.append("scenario irHash does not match persisted bytes")
        # Verify behavior even if an attacker has recomputed a self-consistent hash.
        groups, nodes = executed_nodes(flow, point)
        actual = ir.get("steps", [])
        if len(nodes) != len(actual):
            failures.append("compiled step count changed")
        suppressed = point.get("suppressedOutputCalls") or []
        for node, step in zip(nodes, actual):
            wanted = {k: node.get(k) for k in ("id", "operationRef", "states", "waitMillis", "preparation", "poll")}
            wanted["inputs"] = {**node.get("inputs", {}), **point.get("inputOverrides", {}).get(node["id"], {})}
            wanted["outputs"] = [] if node["id"] in suppressed else node.get("outputs", [])
            wanted["assertions"] = point.get("assertions", {}).get(node["id"], [])
            if any(not equal(value, step.get(k)) for k, value in wanted.items()):
                failures.append(node["id"] + ": compiled request/output/oracle changed")
        expected_groups = [{"id": g["id"], "mode": g["mode"], "callIds": [n["id"] for n in g["calls"]], "assertions": g.get("assertions", [])} for g in groups]
        if not equal(expected_groups, ir.get("executionSteps")):
            failures.append("compiled execution groups changed")
        used = {n["operationRef"] for n in nodes}
        ops = {o["operationId"] + "@" + o["revision"]: o for o in draft["operations"] if o["operationId"] + "@" + o["revision"] in used}
        ir_ops = {o["operationId"] + "@" + o["revision"]: o for o in ir.get("operations", [])}
        if not equal(ops, ir_ops):
            failures.append("compiled operation definitions changed")
        for key, wanted in (("flowId", flow["flowId"]), ("flowRevision", flow["revision"]), ("testPointId", point["id"]),
                            ("initialContext", flow.get("initialContext", {})), ("stateModels", flow.get("stateModels", [])),
                            ("dependencies", flow.get("dependencies", [])), ("intentionallyViolatedRule", point.get("intentionallyViolatedRule"))):
            if not equal(ir.get(key), wanted):
                failures.append("compiled " + key + " changed")
        if flow.get("cleanup") or ir.get("cleanup"):
            missing.append("native cleanup IR requires an independent cleanup verifier")
        session = entry.get("session") or {}
        turn = (session.get("turns") or [{}])[-1]
        context = turn.get("context") or session.get("context") or {}
        expected = {**expected_context, "flowId": flow["flowId"], "flowRevision": flow["revision"],
                    "testPointId": point["id"], "scenarioId": scenario["id"]}
        for key, value in expected.items():
            if not equal(context.get(key), value):
                failures.append("execution context differs: " + key)
        run_ids = [a.get("data", {}).get("runId") for a in session.get("artifacts", []) if a.get("kind") == "RUN" and a.get("id") in {t.get("id") for t in turn.get("tasks", [])}]
        if run_ids != [entry.get("run", {}).get("id")]:
            failures.append("execution session is not bound to this native run")
    except (KeyError, TypeError, ValueError) as error:
        failures.append("malformed compilation evidence: " + str(error))
    return result("compiledIntegrity", failures, missing)


def verify_runtime(entry, draft, point, verification, golden):
    failures, missing, checked, outcomes = [], [], [], []
    context = dict((verification or {}).get("runtimeContext") or {})
    try:
        report = json.loads(entry["run"].get("reportJson") or "{}")
        samples = report.get("samples", [])
        groups, nodes = executed_nodes(draft["flow"], point)
        if any(g["mode"] != "SERIAL" for g in groups):
            missing.append("parallel execution needs independent event ordering")
        operations = {o["operationId"] + "@" + o["revision"]: o for o in draft["operations"]}
        for node in nodes:
            if node.get("states") or node.get("preparation") or node.get("poll"):
                missing.append(node["id"] + ": native state/preparation/poll semantics need additional independent evidence")
            found = [s for s in samples if s.get("label") == "step:" + node["id"]]
            if len(found) != 1:
                missing.append(node["id"] + ": no unique raw response; retries/polls need attempt evidence")
                continue
            sample = found[0]
            response = sample.get("response") or {}
            request = sample.get("request") or {}
            raw_checks = sample.get("checks") or []
            # Even without complete captures, never accept an explicit actual/expected contradiction.
            for check in raw_checks:
                if check.get("result") == "PASS" and check.get("kind") in {"JSON_EQUALS", "JSON_EQUALS_CONTEXT"} and check.get("actualPresent") is True and "actual" in check and "expected" in check and not equal(check["actual"], check["expected"]):
                    failures.append(node["id"] + ": reported PASS contradicts actual/expected")
            if response.get("captureStatus") != "CAPTURED" or response.get("truncated") or response.get("redacted") or "body" not in response or response.get("bodyEncoding") not in {None, "text"}:
                missing.append(node["id"] + ": complete response capture unavailable")
                continue
            body = json.loads(response["body"])
            status = int(response.get("status", sample.get("responseCode")))
            assertions = point["assertions"].get(node["id"], [])
            for check in assertions:
                fresh = evaluate(check, body, status, context)
                checked.append({"callId": node["id"], **fresh})
                if fresh["result"] == "FAIL":
                    failures.append(node["id"] + ": independent assertion failed: " + check["id"])
                elif fresh["result"] == "INCONCLUSIVE":
                    missing.append(node["id"] + ": " + fresh["reason"])
                reported = [c for c in raw_checks if c.get("id") == check["id"] and c.get("kind") == check["kind"]]
                if len(reported) != 1:
                    missing.append(node["id"] + ": reported check is missing or duplicated")
                elif reported[0].get("valueCapture"):
                    missing.append(node["id"] + ": reported check values are incomplete")
                elif fresh["result"] != "INCONCLUSIVE" and (reported[0].get("result") != fresh["result"] or reported[0].get("actualPresent") != fresh.get("actualPresent") or (fresh.get("actualPresent") and not equal(reported[0].get("actual"), str(fresh["actual"]) if check["kind"] == "STATUS_EQUALS" else fresh["actual"]))):
                    failures.append(node["id"] + ": reported assertion disagrees with raw response")
            op = operations[node["operationRef"]]
            if request.get("method") != op["method"]:
                failures.append(node["id"] + ": dispatched HTTP method changed")
            try:
                bindings = resolve_inputs({**node.get("inputs", {}), **point.get("inputOverrides", {}).get(node["id"], {})}, context)
                expected_path = op["path"]
                for key, value in bindings.items():
                    if key.startswith("path."):
                        expected_path = expected_path.replace("{" + key[5:] + "}", str(value))
                url = urlsplit(request.get("url", ""))
                if unquote(url.path) != expected_path:
                    failures.append(node["id"] + ": dispatched path differs from frozen inputs")
                query = parse_qs(url.query, keep_blank_values=True)
                expected_query = {key[6:]: [str(value).lower() if isinstance(value, bool) else str(value)]
                                  for key, value in bindings.items() if key.startswith("query.")}
                if query != expected_query:
                    failures.append(node["id"] + ": dispatched query set differs from frozen inputs")
                for key, value in bindings.items():
                    if key.startswith("query.") and query.get(key[6:]) != [str(value).lower() if isinstance(value, bool) else str(value)]:
                        failures.append(node["id"] + ": dispatched query changed: " + key)
                allowed_origins = (verification or {}).get("serviceOrigins") or []
                if not allowed_origins:
                    missing.append(node["id"] + ": evaluator-owned service origins unavailable")
                elif url.scheme + "://" + url.netloc not in allowed_origins:
                    failures.append(node["id"] + ": request reached a different environment origin")
            except Unverifiable as error:
                missing.append(node["id"] + ": " + str(error))
            for rule in golden.get("outcomeRules", []):
                if rule.get("method", "GET") == op["method"] and rule["endpoint"] == op["path"]:
                    verdict = outcome_rule(rule, body, status, context)
                    outcomes.append({"id": rule["id"], "status": verdict})
                    if verdict == "FAIL":
                        failures.append(rule["id"] + ": independent business requirement violated")
                    elif verdict == "INCONCLUSIVE":
                        missing.append(rule["id"] + ": independent business oracle unavailable")
            for output in node.get("outputs", []):
                if node["id"] in (point.get("suppressedOutputCalls") or []):
                    continue
                if output.get("sensitive"):
                    missing.append(node["id"] + ": sensitive output cannot be independently replayed")
                else:
                    value = select(body, output["path"])
                    if output["key"] in context:
                        failures.append(node["id"] + ": output overwrites an existing oracle context key")
                    if output.get("type") and not schema_accepts({"type": output["type"]}, value):
                        failures.append(node["id"] + ": extracted output has the wrong type")
                    context[output["key"]] = value
        return result("independentExecution", failures, missing, checks=checked, outcomeRules=outcomes,
                      boundary="recomputed from captured HTTP; target-side state checks are supplied by the isolated effectiveness runner")
    except Unverifiable as error:
        return result("independentExecution", failures, missing + [str(error)])
    except (KeyError, TypeError, ValueError, IndexError) as error:
        return result("independentExecution", failures + ["invalid raw execution evidence: " + str(error)], missing)
