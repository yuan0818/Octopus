#!/usr/bin/env python3
"""Run fixed regressions, score exports, or drive a native Agent evaluation."""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import xml.etree.ElementTree as ET

if __package__ in {None, ""}:
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
    from evals.agent.scoring import (canonical, candidates, context_valid, current, digest, read_json,
                         score_bundle, summarize, unwrap)
else:
    from .scoring import (canonical, candidates, context_valid, current, digest, read_json,
                          score_bundle, summarize, unwrap)

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
API = "/api/business-testing"
AGENT = API + "/agent/sessions"
from evals.agent.metrics import reliability, quality_metrics, paired_delta
from evals.agent import campaign
from evals.agent.corpus import tasks as capability_tasks


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_suffix(path.suffix + ".tmp")
    temp.write_text(json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    temp.replace(path)


def dataset():
    data = read_json(HERE / "dataset.json")
    if data.get("schemaVersion") != 1 or not data.get("version"):
        raise ValueError("unsupported dataset version")
    ids = [s["id"] for s in data["replay"]]
    if not ids or len(ids) != len(set(ids)):
        raise ValueError("empty or duplicate replay IDs")
    for sample in data["replay"]:
        if not sample.get("checks"):
            raise ValueError("sample without checks: " + sample["id"])
        for check in sample["checks"]:
            if not re.fullmatch(r"[a-z][a-z0-9-]*", check["module"]) or not re.fullmatch(r"[\w.]+", check["test"]):
                raise ValueError("invalid Gradle selector")
            cls, method = check["test"].rsplit(".", 1)
            path = ROOT / check["module"] / "src/test/java" / (cls.replace(".", "/") + ".java")
            if not path.is_file() or not re.search(r"\b" + method + r"\s*\(", path.read_text()):
                raise ValueError("missing regression selector: " + check["test"])
    goldens = [read_json(HERE / file) for file in data["golden"]]
    all_ids = ids + [g["id"] for g in goldens]
    if len(all_ids) != len(set(all_ids)):
        raise ValueError("duplicate dataset IDs")
    for gold in goldens:
        if gold.get("schemaVersion") != 1 or not gold.get("cases") or not gold.get("goal"):
            raise ValueError("invalid golden task")
        if len({c["id"] for c in gold["cases"]}) != len(gold["cases"]):
            raise ValueError("duplicate golden case identity")
        for case in gold["cases"]:
            if not case.get("calls"):
                raise ValueError("golden case without calls")
            for call in case["calls"]:
                if call["method"] != "GET" or not call["path"].startswith("/api/") or not call.get("checks"):
                    raise ValueError("v1 live suite supports read-only GET cases with business oracles")
    data["goldens"] = goldens
    data["capabilityTasks"] = capability_tasks()
    # Include private faults, contracts and evaluator implementation in report compatibility.
    data["evaluatorDigest"] = digest({str(p.relative_to(HERE)): __import__("hashlib").sha256(p.read_bytes()).hexdigest()
        for p in sorted(HERE.rglob("*")) if p.is_file() and p.suffix in {".py", ".json"}
        and not set(p.relative_to(HERE).parts) & {"results", "__pycache__"}
        and p.name not in {"local-context.json", "local-verification.json"}})
    return data


def selected(items, ids):
    if not ids:
        return items
    requested = set(ids.split(","))
    missing = requested - {i["id"] for i in items}
    if missing:
        raise ValueError("unknown case IDs: " + ", ".join(sorted(missing)))
    return [i for i in items if i["id"] in requested]


def metadata(data):
    def git(*args):
        return subprocess.run(["git", *args], cwd=ROOT, text=True, capture_output=True, check=True).stdout.strip()
    changes = git("status", "--porcelain")
    # Include untracked dataset and implementation bytes, not only a dirty boolean.
    paths = git("ls-files", "--cached", "--others", "--exclude-standard").splitlines()
    tree = {p: __import__("hashlib").sha256((ROOT / p).read_bytes()).hexdigest() for p in paths if (ROOT / p).is_file() and not (ROOT / p).is_symlink()}
    return {"generatedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "datasetVersion": data["version"],
            "datasetDigest": digest(data), "gitCommit": git("rev-parse", "HEAD"),
            "worktreeDirty": bool(changes), "worktreeDigest": digest(tree)}


def finish(out, mode, data, results, experiment=None):
    groups = {key: {} for key in ("family", "split")}
    for key in groups:
        for value in sorted({r[key] for r in results if key in r}):
            subset = [r for r in results if r.get(key) == value]
            groups[key][value] = {"summary": summarize(subset), "reliability": reliability(subset)}
    report = {"formatVersion": 2, "mode": mode, **metadata(data), "summary": summarize(results), "results": results,
              "experiment": experiment, "reliability": reliability(results), "quality": quality_metrics(results), "groups": groups}
    write_json(out / "report.json", report)
    lines = ["# Agent evaluation", "", f"Mode: `{mode}` · Dataset: `{data['version']}`", "",
             f"PASS: {report['summary']['counts'].get('PASS', 0)} / {len(results)} (all samples remain in the denominator)", "",
             "| Sample | Result | Evidence |", "| --- | --- | --- |"]
    for r in results:
        lines.append(f"| {r['id']} | {r['status']} | {r.get('evidenceLevel', mode)} |")
    lines += ["", "## Effectiveness and reliability", "",
              "| Trial | Reference pass | False positive | Detected / valid faults | Detection lower bound |", "| --- | --- | --- | --- | --- |"]
    for r in results:
        m = r.get("metrics", {})
        if "validFaults" in m:
            lines.append(f"| {r['id']} | {m['referencePassRate']:.3f} | {m['referenceFalsePositiveRate']:.3f} | {m['detectedFaults']} / {m['validFaults']} | {m['detectionRateLowerBound']} |")
    lines += ["", "Repeated trials (task macro; insufficient repeats stay null):", "", "```json",
              json.dumps(report["reliability"]["repeatedSuccess"], indent=2), "```", "",
              "Provider cost and human adjudication (unknown stays null):", "", "```json", json.dumps(report["quality"], indent=2), "```"]
    lines += ["", "## Failures and missing evidence", ""]
    for r in results:
        for d in r.get("dimensions", []):
            if d["status"] not in {"PASS", "NOT_RUN"}:
                detail = json.dumps(d["detail"], ensure_ascii=False).replace("`", "'").replace("\n", " ")
                lines.append(f"- {r['id']} / {d['name']}: {d['status']} — {detail}")
    lines += ["", "Replay uses fixed model responses; it is not a live model success rate.",
              "Native scoring verifies Git excerpts, compiled behavior and captured responses when evaluator-owned verification is supplied; it does not attest deployed binaries.",
              "Isolated HTTP mutation results measure the frozen candidate on the synthetic fixture, not production coverage. Human calibration is not Agent performance.",
              "Holdout is a family split and public-input protocol, not proof that a model has never seen this open benchmark.",
              "Missing provider usage remains null; no estimated token cost is reported.", ""]
    (out / "report.md").write_text("\n".join(lines), encoding="utf-8")
    print(json.dumps({k: v for k, v in report["summary"].items() if k != "dimensions"}, ensure_ascii=False))
    print(out / "report.md")
    return 0 if results and all(r["status"] == "PASS" for r in results) else 1


def replay(args, data, out):
    samples = selected(data["replay"], args.cases)
    grouped = {}
    for sample in samples:
        for check in sample["checks"]:
            grouped.setdefault(check["module"], set()).add(check["test"])
    # Each invocation writes to a new, explicit XML directory: cached/stale reports cannot pass.
    init = out / "evaluation.init.gradle"
    init.write_text("""allprojects {
    tasks.withType(Test).configureEach {
        reports.junitXml.outputLocation = file(System.getProperty('octopus.eval.xml') + '/' + project.name)
        outputs.upToDateWhen { false }
    }
}
""", encoding="utf-8")
    command = [str(ROOT / "gradlew"), "--no-daemon", "--no-build-cache", "--continue", "-I", str(init),
               "-Doctopus.eval.xml=" + str(out / "junit")]
    for module, tests in sorted(grouped.items()):
        command.append(":" + module + ":test")
        for test in sorted(tests):
            command.extend(["--tests", test])
    write_json(out / "command.json", command)
    print("Running", sum(len(t) for t in grouped.values()), "fixed production regression checks", flush=True)
    started = time.monotonic()
    with (out / "gradle.log").open("w") as log:
        process = subprocess.Popen(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = process.wait(timeout=args.timeout)
        except (subprocess.TimeoutExpired, KeyboardInterrupt):
            import signal
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait()
            code = 124
    tests = {}
    for file in (out / "junit").glob("*/TEST-*.xml"):
        for test in ET.parse(file).getroot().iter("testcase"):
            name = test.attrib["classname"] + "." + test.attrib["name"].removesuffix("()")
            state = "FAIL" if test.find("failure") is not None or test.find("error") is not None else "INCONCLUSIVE" if test.find("skipped") is not None else "PASS"
            tests[(file.parent.name, name)] = {"status": state, "seconds": float(test.attrib.get("time", 0)), "xml": str(file.relative_to(out))}
    results = []
    for sample in samples:
        dimensions = [{"name": check["test"], **tests.get((check["module"], check["test"]), {"status": "INCONCLUSIVE"}),
                       "detail": tests.get((check["module"], check["test"]), "test did not execute")}
                      for check in sample["checks"]]
        statuses = [d["status"] for d in dimensions]
        status = "FAIL" if "FAIL" in statuses else "INCONCLUSIVE" if "INCONCLUSIVE" in statuses else "PASS"
        results.append({"id": sample["id"], "title": sample["title"], "stage": sample["stage"], "status": status,
                        "evidenceLevel": "FIXED_REPLAY", "dimensions": dimensions,
                        "metrics": {"latencySeconds": sum(d.get("seconds", 0) for d in dimensions) if all("seconds" in d for d in dimensions) else None}})
    invocation = {"exitCode": code, "log": "gradle.log", "elapsedSeconds": time.monotonic() - started}
    write_json(out / "invocation.json", invocation)
    if code and all(r["status"] == "PASS" for r in results):
        for result in results:
            result["status"] = "INCONCLUSIVE"
            result["dimensions"].append({"name": "process", "status": "INCONCLUSIVE", "detail": invocation})
    return finish(out, "replay", data, results)


class Client:
    def __init__(self, base, timeout=30):
        parts = urllib.parse.urlsplit(base)
        if parts.scheme not in {"http", "https"} or not parts.netloc or parts.username or parts.password or parts.query or parts.fragment:
            raise ValueError("api-url must be an HTTP(S) origin without credentials/query")
        self.base, self.timeout = base.rstrip("/"), timeout

    def request(self, path, body=None):
        headers = {"Content-Type": "application/json"}
        token = os.environ.get("OCTOPUS_EVAL_TOKEN")
        if token:
            headers["Authorization"] = "Bearer " + token
        request = urllib.request.Request(self.base + path, headers=headers,
                                         data=None if body is None else json.dumps(body).encode())
        # POSTs are never retried implicitly, including an ambiguous transport failure.
        with urllib.request.urlopen(request, timeout=self.timeout) as response:
            return json.load(response)


def poll(client, session, timeout, interval, persist):
    deadline = time.monotonic() + timeout
    while True:
        persist(session)
        turn, _ = current(session)
        if turn.get("state") not in {"QUEUED", "RUNNING"}:
            return session
        if time.monotonic() >= deadline:
            raise TimeoutError("Agent deadline exceeded; remote task retained, last snapshot saved")
        time.sleep(min(interval, max(0, deadline - time.monotonic())))
        session = client.request(AGENT + "/" + session["id"])


def start_session(client, context, title, goal, builtin, persist, documents=None):
    session = client.request(AGENT, {"id": str(uuid.uuid4()), "title": title, "context": context})
    persist(session)
    session = client.request(AGENT + "/" + session["id"] + "/messages", {
        "requestId": str(uuid.uuid4()), "revision": session["revision"], "content": goal,
        "context": context, "documents": documents or [], "builtinTask": builtin})
    persist(session)
    return session


def execute_candidates(client, bundle, args, save):
    for draft in candidates(bundle["generation"]):
        flow = draft["flow"]
        if any(op.get("method") != "GET" for op in draft["operations"]) or flow.get("cleanup") or any(n.get("preparation") for n in flow["nodes"]):
            raise ValueError("v1 execution allows only GET flows without cleanup or preparation scripts")
    for draft in candidates(bundle["generation"]):
        flow = draft["flow"]
        saved = client.request(API + "/flows", flow)
        # Check before acceptance; never repair or rewrite the generated flow.
        compare = dict(saved["definition"])
        compare["revision"] = flow["revision"]
        if canonical(compare) != canonical(flow):
            raise ValueError("saved flow differs from generated draft")
        confirmed = client.request(API + f"/flows/{flow['flowId']}/{saved['definition']['revision']}/decision",
                                   {"expectedHash": saved["hash"], "accept": True})
        for point in flow["testPoints"]:
            entry = {"flowId": flow["flowId"], "testPointId": point["id"], "confirmedFlow": confirmed}
            bundle["executions"].append(entry)
            save()
            scenario = client.request(API + "/scenarios", {"flowId": flow["flowId"], "flowRevision": confirmed["definition"]["revision"],
                                       "testPointId": point["id"], "changeEvidenceRefs": []})
            entry["scenario"] = scenario
            context = {**bundle["context"], "flowId": flow["flowId"], "flowRevision": confirmed["definition"]["revision"],
                       "testPointId": point["id"], "scenarioId": scenario["id"]}
            def persist(session):
                entry["session"] = session
                save()
            session = start_session(client, context, "Evaluation run " + bundle["caseId"],
                                    "执行这份生成的只读用例并观察结果。保持所有输入和预期，不按实际响应修改断言，不自动重放业务请求。", "RUN_SCENARIO", persist)
            session = poll(client, session, args.timeout, args.poll_interval, persist)
            turn, _ = current(session)
            if turn.get("state") != "WAITING_EXECUTION":
                raise ValueError("expected WAITING_EXECUTION before explicit execution")
            pending = [t for t in turn["tasks"] if t.get("plan", {}).get("action") == "RUN_SCENARIO"]
            if len(pending) != 1:
                raise ValueError("expected one RUN_SCENARIO task")
            session = client.request(AGENT + "/" + session["id"] + "/commands/execute", {"revision": session["revision"], "taskId": pending[0]["id"]})
            session = poll(client, session, args.timeout, args.poll_interval, persist)
            _, artifacts = current(session)
            runs = [a["data"]["runId"] for a in artifacts if a.get("kind") == "RUN"]
            if len(runs) != 1:
                raise ValueError("run did not produce exactly one native result")
            entry["run"] = client.request(API + "/runs/" + runs[0])
            save()


def live(args, data, out):
    context = read_json(Path(args.context))
    if not context_valid(context) or set(context) - {"repository", "model", "environment"}:
        raise ValueError("context needs only repository (full commit), model, environment")
    client = Client(args.api_url)
    verification = read_json(Path(args.verification)) if getattr(args, "verification", None) else None
    results = []
    golden_tasks = selected(data["goldens"], args.cases)
    experiment = {"protocolVersion": 2, "timeoutSeconds": args.timeout, "repeat": args.repeat,
                  "execute": args.execute, "taskIds": [g["id"] for g in golden_tasks],
                  "target": {k: context[k] for k in ("repository", "environment")}}
    # Save the whole plan before the first call. Interrupted and unstarted attempts stay visible.
    write_json(out / "manifest.json", {"formatVersion": 1, "experiment": experiment, "samples": [
        {"id": g["id"] + f"-{repeat}", "caseId": g["id"], "artifact": f"artifacts/{g['id']}-{repeat}.json"}
        for g in golden_tasks for repeat in range(1, args.repeat + 1)]})
    for golden in golden_tasks:
        for repeat in range(1, args.repeat + 1):
            name = golden["id"] + f"-{repeat}"
            print("Evaluating", name, flush=True)
            bundle = {"formatVersion": 1, "caseId": golden["id"], "context": context, "executions": []}
            file = out / "artifacts" / (name + ".json")
            def save():
                write_json(file, bundle)
            def persist(session):
                bundle["generation"] = session
                save()
            started = time.monotonic()
            phase = "GENERATION"
            try:
                session = start_session(client, context, "Evaluation " + name, golden["goal"], "GENERATE_CASES", persist)
                bundle["generation"] = poll(client, session, args.timeout, args.poll_interval, persist)
                design_result = score_bundle(bundle, golden, verification=verification)
                if args.execute and design_result["status"] == "PASS":
                    phase = "EXECUTION"
                    execute_candidates(client, bundle, args, save)
            except (OSError, ValueError, KeyError, TypeError) as error:
                kind = "TIMEOUT" if isinstance(error, TimeoutError) else "TRANSPORT" if isinstance(error, OSError) else "PROTOCOL"
                bundle["collectionError"] = {"phase": phase, "kind": kind, "message": type(error).__name__ + ": " + str(error)}
            finally:
                bundle["latencySeconds"] = time.monotonic() - started
                save()
            result = score_bundle(bundle, golden, args.execute, verification)
            result["id"], result["artifact"] = name, str(file.relative_to(out))
            result["taskId"] = golden["id"]
            campaign.attach_telemetry(result, campaign.load_events(getattr(args, "telemetry", None)), name)
            results.append(result)
    return finish(out, "live", data, results, experiment=experiment)


def score(args, data, out):
    goldens = {g["id"]: g for g in selected(data["goldens"], args.cases)}
    records = read_json(Path(args.manifest))
    if records.get("formatVersion") != 1 or not records.get("samples"):
        raise ValueError("manifest requires formatVersion=1 and nonempty samples")
    results, seen = [], set()
    verification = read_json(Path(args.verification)) if getattr(args, "verification", None) else None
    for sample in records["samples"]:
        if sample["caseId"] not in goldens or sample["id"] in seen:
            raise ValueError("unknown case or duplicate sample identity")
        seen.add(sample["id"])
        try:
            file = Path(args.manifest).resolve().parent / sample["artifact"]
            bundle = read_json(file)
            result = score_bundle(bundle, goldens[sample["caseId"]], args.require_execution, verification)
        except (OSError, ValueError) as error:
            result = {"status": "INCONCLUSIVE", "dimensions": [{"name": "artifact", "status": "INCONCLUSIVE", "detail": str(error)}]}
        result["id"] = sample["id"]
        result["taskId"] = sample["caseId"]
        campaign.attach_telemetry(result, campaign.load_events(getattr(args, "telemetry", None)), sample["id"])
        results.append(result)
    missing = set(goldens) - {s["caseId"] for s in records["samples"]}
    for case in sorted(missing):
        results.append({"id": case, "status": "INCONCLUSIVE", "dimensions": [{"name": "sample", "status": "INCONCLUSIVE", "detail": "no artifact supplied for selected golden task"}]})
    return finish(out, "score", data, results, experiment=records.get("experiment"))


def compare_reports(before, after):
    for key in ("datasetVersion", "datasetDigest", "mode"):
        if before.get(key) != after.get(key) or key not in before:
            raise ValueError("reports are not comparable: " + key)
    if before.get("experiment") != after.get("experiment"):
        raise ValueError("reports are not comparable: task plan, fixture or budgets changed")
    baseline = {r["id"]: r for r in before["results"]}
    candidate = {r["id"]: r for r in after["results"]}
    if len(baseline) != len(before["results"]) or len(candidate) != len(after["results"]) or set(baseline) != set(candidate):
        raise ValueError("reports must have the same unique sample identities")
    changes, metric_changes = [], []
    for id, old in baseline.items():
        new = candidate[id]
        if old.get("scope") != new.get("scope") or old.get("evidenceLevel") != new.get("evidenceLevel"):
            raise ValueError("evidence scope changed: " + id)
        def target(result):
            context = next((d["detail"] for d in result.get("dimensions", []) if d["name"] == "context"), {})
            return {k: context.get(k) for k in ("repository", "environment")}
        if target(old).get("repository") and target(new).get("repository") and target(old) != target(new):
            raise ValueError("repository version or environment changed: " + id)
        if old["status"] != new["status"]:
            changes.append({"id": id, "before": old["status"], "after": new["status"],
                            "regression": old["status"] == "PASS" and new["status"] != "PASS"})
        for metric, higher_better in (("referencePassRate", True), ("referenceFalsePositiveRate", False), ("detectionRateLowerBound", True)):
            previous, value = old.get("metrics", {}).get(metric), new.get("metrics", {}).get(metric)
            if previous is not None and value is not None and previous != value:
                metric_changes.append({"id": id, "metric": metric, "before": previous, "after": value,
                                       "regression": value < previous if higher_better else value > previous})
    return {"datasetVersion": before["datasetVersion"], "changes": changes,
            "metricChanges": metric_changes,
            "regressions": len({c["id"] for c in changes + metric_changes if c["regression"]}),
            "passRateDelta": after["summary"]["passRate"] - before["summary"]["passRate"],
            "paired": paired_delta(before["results"], after["results"])}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="mode", required=True)
    sub.add_parser("list")
    comparison = sub.add_parser("compare")
    comparison.add_argument("--baseline", required=True)
    comparison.add_argument("--candidate", required=True)
    sub.add_parser("self-check").add_argument("--out")
    efficacy = sub.add_parser("effectiveness")
    source = efficacy.add_mutually_exclusive_group(required=True)
    source.add_argument("--suite")
    source.add_argument("--bundle")
    efficacy.add_argument("--context", help="isolated fixture context JSON; never service credentials")
    efficacy.add_argument("--families")
    efficacy.add_argument("--max-requests", type=int, default=100)
    efficacy.add_argument("--max-seconds", type=float, default=30)
    efficacy.add_argument("--out")
    for mode in ("campaign", "export"):
        p = sub.add_parser(mode)
        p.add_argument("--split", choices=["dev", "holdout", "all"], default="dev")
        p.add_argument("--cases")
        p.add_argument("--repeat", type=int, default=5)
        p.add_argument("--seed", type=int, default=20261207)
        p.add_argument("--max-requests", type=int, default=100)
        p.add_argument("--max-seconds", type=float, default=30)
        p.add_argument("--max-cases", type=int, default=20)
        p.add_argument("--max-model-tokens", type=int, help="input+output across all model attempts; requires complete evaluator telemetry")
        p.add_argument("--max-agent-tool-calls", type=int, help="total tool calls; requires complete evaluator telemetry")
        p.add_argument("--timeout", type=float, default=900)
        p.add_argument("--out")
        if mode == "campaign":
            source = p.add_mutually_exclusive_group(required=True)
            source.add_argument("--adapter-url", help="public-task JSON in; {suite:...} or {bundle:...} JSON out")
            source.add_argument("--native-api-url", help="generate through the native Octopus Agent API")
            source.add_argument("--manifest", help="import candidates against the complete planned denominator")
            source.add_argument("--baseline", choices=["strong", "status-only"], help="human calibration, not Agent performance")
            p.add_argument("--context", help="native Agent context JSON")
            p.add_argument("--verification", help="native evaluator sourceRoot JSON; analyzed commit must exclude all evals/agent files")
            p.add_argument("--telemetry", help="evaluator-owned JSONL usage/adjudication events")
            p.add_argument("--agent-label", help="model/config identifier recorded with every trial")
    for mode in ("replay", "score", "live"):
        p = sub.add_parser(mode)
        p.add_argument("--cases", help="comma-separated dataset IDs; default all in this mode")
        p.add_argument("--out", help="new result directory (never reuse a previous run)")
        if mode == "replay":
            p.add_argument("--timeout", type=float, default=1200)
        if mode == "score":
            p.add_argument("--telemetry")
            p.add_argument("--manifest", required=True)
            p.add_argument("--require-execution", action="store_true")
            p.add_argument("--verification", help="evaluator-owned Git root and runtime context/origins JSON")
        if mode == "live":
            p.add_argument("--telemetry")
            p.add_argument("--verification", required=True, help="evaluator-owned Git root and runtime context/origins JSON")
            p.add_argument("--context", required=True)
            p.add_argument("--api-url", required=True)
            p.add_argument("--repeat", type=int, default=1)
            p.add_argument("--timeout", type=float, default=900)
            p.add_argument("--poll-interval", type=float, default=2)
            p.add_argument("--execute", action="store_true", help="also accept unchanged drafts and explicitly authorize native read-only runs")
    args = parser.parse_args(argv)
    data = dataset()
    if args.mode == "compare":
        result = compare_reports(read_json(Path(args.baseline)), read_json(Path(args.candidate)))
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 1 if result["regressions"] else 0
    if args.mode == "list":
        for kind, items in (("replay", data["replay"]), ("live", data["goldens"]), ("capability", data["capabilityTasks"])):
            for sample in items:
                print(kind, sample["id"], sample.get("title", sample.get("goal")), sep="\t")
        return 0
    if getattr(args, "timeout", 1) <= 0 or getattr(args, "poll_interval", 1) <= 0 or not 1 <= getattr(args, "repeat", 1) <= 100:
        parser.error("timeout/poll-interval must be positive; repeat must be 1..100")
    if any(getattr(args, key, 1) <= 0 for key in ("max_requests", "max_seconds", "max_cases")):
        parser.error("case/request/time budgets must be positive")
    if any(getattr(args, key, None) is not None and getattr(args, key) <= 0 for key in ("max_model_tokens", "max_agent_tool_calls")):
        parser.error("optional model/tool budgets must be positive")
    if getattr(args, "native_api_url", None) and not (args.context and args.verification):
        parser.error("native campaign requires --context and --verification")
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + uuid.uuid4().hex[:8]
    out = Path(args.out).resolve() if args.out else HERE / "results" / stamp
    out.mkdir(parents=True, exist_ok=False)
    return {"replay": replay, "live": live, "score": score, "effectiveness": campaign.effectiveness,
            "self-check": campaign.self_check, "campaign": campaign.run, "export": campaign.export}[args.mode](args, data, out)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, KeyError) as error:
        print(f"evaluation configuration error: {error}", file=sys.stderr)
        sys.exit(2)
