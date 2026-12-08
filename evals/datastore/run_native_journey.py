#!/usr/bin/env python3
"""New Agent chat -> source-based design -> saved flow -> new scenario -> Agent execution.

No preloaded flows or authored query candidates. Uses the real local Octopus API,
read-only business MySQL, a disposable Redis cache and isolated Spring metadata.
"""
import argparse
import http.server
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

from run_integration import ROOT, command, port, wait_ready
from run_live import registry_environment, digest

COMMIT = "7eda852fd72e38fb60bf6db695158ff5100396de"
PREFIX = "octopus:analysis-task:self-validation:"


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")


def api(url, method="GET", body=None):
    request = urllib.request.Request(url, None if body is None else json.dumps(body).encode(), {"Content-Type": "application/json"}, method=method)
    try:
        with urllib.request.urlopen(request, timeout=90) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"HTTP {error.code} {urllib.parse.urlsplit(url).path}: {error.read().decode()[:1500]}") from None


def redis_command(redis_port, *parts):
    # Minimal RESP client for the isolated cache fixture; never used to execute model output.
    with socket.create_connection(("127.0.0.1", redis_port), timeout=5) as connection:
        chunks = [str(x).encode() if not isinstance(x, bytes) else x for x in parts]
        connection.sendall(b"*" + str(len(chunks)).encode() + b"\r\n" + b"".join(b"$" + str(len(x)).encode() + b"\r\n" + x + b"\r\n" for x in chunks))
        stream = connection.makefile("rb")
        line = stream.readline()
        if line[:1] == b"+": return line[1:-2].decode()
        if line[:1] == b":": return int(line[1:-2])
        if line[:1] == b"$":
            size = int(line[1:-2])
            return None if size < 0 else stream.read(size + 2)[:-2].decode()
        raise RuntimeError("Redis fixture command failed")


class CacheAdapter:
    def __init__(self, redis_port):
        self.port, self.fault, self.backend_calls = redis_port, "REFERENCE", 0
        owner = self
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def do_GET(self):
                if self.path != "/api/analysis/tasks/5":
                    self.send_response(404); self.end_headers(); return
                cached = redis_command(owner.port, "GET", PREFIX + "5")
                if cached is None:
                    document = api("http://127.0.0.1:8080/api/analysis/tasks/5")
                    owner.backend_calls += 1
                    stored = json.loads(json.dumps(document))
                    if owner.fault == "STALE_STATUS": stored["data"]["status"] = "PENDING"
                    if owner.fault != "MISSING": redis_command(owner.port, "SETEX", PREFIX + "5", 120, json.dumps(stored))
                else: document = json.loads(cached)
                raw = json.dumps(document).encode()
                self.send_response(200); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(raw))); self.end_headers(); self.wfile.write(raw)
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True); self.thread.start()
        self.url = f"http://127.0.0.1:{self.server.server_port}"

    def reset(self, fault):
        self.fault = fault; redis_command(self.port, "DEL", PREFIX + "5")

    def snapshot(self):
        value = redis_command(self.port, "GET", PREFIX + "5")
        return {"key": PREFIX + "5", "payload": None if value is None else json.loads(value), "ttl": redis_command(self.port, "TTL", PREFIX + "5"), "backendCalls": self.backend_calls}

    def close(self): self.server.shutdown(); self.server.server_close(); self.thread.join(timeout=5)


def ready(process, path, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline and process.poll() is None:
        try:
            data = json.loads(path.read_text())
            if data.get("url"): return data["url"]
        except (FileNotFoundError, json.JSONDecodeError): pass
        time.sleep(.25)
    raise RuntimeError(f"Service did not become ready: {path.name}")


def wait_chat(base, session_id, folder, expected_wait=False):
    deadline, last = time.monotonic() + 1800, None
    while time.monotonic() < deadline:
        session = api(base + "/agent/sessions/" + session_id)
        turn = session["turns"][-1]
        state = (turn["state"], tuple((x["plan"]["action"], x["state"]) for x in turn["tasks"]))
        write(folder / "latest-session.json", session)
        if state != last:
            write(folder / f"session-{session['revision']}.json", session)
            print("AGENT", state, flush=True); last = state
        if turn["state"] not in ("QUEUED", "RUNNING"):
            if turn["state"] == "WAITING_EXECUTION" and expected_wait: return session
            # Native Agent finish() emits READY with phase=COMPLETED; individual tasks
            # use COMPLETED. A completed orchestration is not yet an executed scenario.
            if not finished_turn(turn): raise RuntimeError(f"Agent stopped: {turn['state']} {turn.get('error')}")
            return session
        time.sleep(2)
    raise RuntimeError("Agent journey deadline exceeded")


def finished_turn(turn):
    return (turn.get("state") == "READY" and turn.get("phase") == "COMPLETED"
            and bool(turn.get("tasks")) and all(t.get("state") == "COMPLETED" for t in turn["tasks"]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--runtime", choices=("podman", "docker"), default="podman")
    args = parser.parse_args(); out = args.out.resolve(); out.mkdir(parents=True, exist_ok=False)
    report = {"status": "INCOMPLETE", "entrypoint": "native Agent REST APIs", "preloadedFlows": 0, "cacheAdapterIsTestOnly": True}
    processes, containers, cache = [], [], None
    try:
        models = api("http://127.0.0.1:8083/api/business-flow/models"); model = models[0]; report["model"] = model
        scope = next(s for s in api("http://127.0.0.1:8080/api/query/repository-scopes")["data"] if any(m["projectId"] == 8 for m in s["modules"]))
        before = api("http://127.0.0.1:8080/api/analysis/tasks/5"); write(out / "business-before.json", before)
        if before["data"]["commitId"] != COMMIT or before["data"]["status"] != "COMPLETED": raise RuntimeError("Business prerequisite changed")
        credentials = registry_environment("octopus-review-agent")
        deployed = json.loads(command(["docker", "inspect", "octopus-api"]))[0]
        live_env = dict(x.split("=", 1) for x in deployed["Config"]["Env"] if "=" in x)
        database = urllib.parse.urlsplit(live_env["SPRING_DATASOURCE_URL"].removeprefix("jdbc:")).path.strip("/")
        redis = "octopus-native-redis-" + uuid.uuid4().hex[:12]; containers.append(redis)
        command([args.runtime, "run", "-d", "--rm", "--name", redis, "-p", "127.0.0.1::6379", "docker.io/library/redis:7-alpine", "redis-server", "--save", "", "--appendonly", "no"])
        wait_ready(args.runtime, redis, ["redis-cli", "ECHO", "1"]); redis_port = int(port(args.runtime, redis, 6379)); cache = CacheAdapter(redis_port)
        with tempfile.TemporaryDirectory(prefix="octopus-native-journey-") as temporary:
            temp = Path(temporary); java = Path(os.environ["JAVA_HOME"]) / "bin/java"
            env = {**os.environ, "OCTOPUS_NATIVE_JOURNEY": "true", "OCTOPUS_LIVE_OUTPUT": str(out), "OCTOPUS_LIVE_BOOTSTRAP": str(temp), "OCTOPUS_LIVE_MODEL": model["name"]}
            init = temp / "journey.gradle"
            init.write_text("""gradle.projectsEvaluated {
  [':octopus-review-agent', ':octopus-scenario-runner'].each { name ->
    def p = gradle.rootProject.project(name)
    p.tasks.register('nativeJourneyClasspath') {
      dependsOn p.tasks.named('testClasses')
      doLast { new File(System.getenv('OCTOPUS_LIVE_BOOTSTRAP'), p.name + '.classpath').text = p.sourceSets.test.runtimeClasspath.asPath }
    }
  }
}
""")
            command([str(ROOT / "gradlew"), "-I", str(init), ":octopus-review-agent:nativeJourneyClasspath", ":octopus-scenario-runner:nativeJourneyClasspath", ":octopus-jmeter-ext:distribution", "--console=plain"], env=env, log=out / "build.log")
            jmeter = temp / "jmeter"; shutil.copytree(ROOT / "data/tools/apache-jmeter-5.6.3", jmeter); shutil.copytree(ROOT / "octopus-jmeter-ext/build/jmeter-extension", jmeter, dirs_exist_ok=True)
            for name, module, main_class, extra in [
                ("model", "octopus-review-agent", "io.yuan.octopus.review.service.DatastoreLiveModelServer", credentials),
                ("scenario", "octopus-scenario-runner", "io.yuan.octopus.scenario.testing.NativeDatastoreScenarioServer", {"OCTOPUS_ENCRYPTION_KEY": credentials["OCTOPUS_ENCRYPTION_KEY"]}),
            ]:
                with (out / f"{name}-server.log").open("w") as log:
                    process = subprocess.Popen([str(java), "-cp", (temp / (module + ".classpath")).read_text(), main_class], cwd=ROOT, env={**env, **extra, "JMETER_HOME": str(jmeter)}, stdout=log, stderr=subprocess.STDOUT)
                processes.append((name, process)); address = ready(process, out / f"{name}-server.json")
                if name == "model": env["OCTOPUS_LIVE_MODEL_URL"] = address
                else: base = address
            report["serviceUrl"] = base
            if api(base + "/flows") or api(base + "/scenarios"): raise RuntimeError("Scenario store was not empty")
            context_body = {"repositoryKey": scope["key"], "modulePath": "code-intelligence", "environment": "native-eval", "version": None,
                "definition": {"description": "真实 Octopus 分析任务查询；测试缓存适配层透明转发 GET，完整响应写入隔离 Redis。缓存行为来自已确认的测试环境契约，不是原源码已有功能。",
                    "businessRules": "只查询 analysisTaskId 已完成任务，不创建或修改业务任务；MySQL 同一 id 与 commit_id 必须恰好一条；Redis 存储完整 API 响应 JSON，data.status 必须 COMPLETED，TTL 必须为正数。本地测试入口已实际 GET 成功，无网关鉴权或 Token 要求。analysisTaskId=5 已实际确认为 COMPLETED 且 commitId 与 expectedCommit 一致。缓存由隔离适配层在冷 GET 时写入，无需预先手动造数；返回给调用方的内容是完整真实 API JSON。TTL 目标仅为正数，无额外上界要求。",
                    "baseUrl": cache.url, "connections": [
                        {"id": "business_mysql", "name": "任务数据库", "kind": "mysql", "host": "127.0.0.1", "port": 3306, "database": database, "notes": "analysis_task(id BIGINT PRIMARY KEY,status VARCHAR(20),commit_id VARCHAR(100),branch VARCHAR(200),error_message TEXT NULL)。analysis_task_step(id BIGINT PRIMARY KEY,task_id BIGINT,step_name VARCHAR(50),status VARCHAR(20))。实体位于 code-intelligence/src/main/java/io/yuan/octopus/entity/AnalysisTask.java、AnalysisTaskStep.java。", "security": "plain"},
                        {"id": "task_cache", "name": "隔离任务缓存", "kind": "redis", "host": "127.0.0.1", "port": redis_port, "database": "0", "notes": f"测试缓存适配层：String key={PREFIX}{{task.id}}，值为完整 API 响应 JSON，结构 {{code:200,success:true,data:{{id:integer,status:string,commitId:string,steps:array}}}}。GET 返回此 JSON；TTL 整数秒，默认 120，-1 永久、-2 不存在。task.id 由当前 HTTP $.body.data.id 提取。", "security": "plain"}],
                    "variables": [{"key": "analysisTaskId", "type": "integer", "value": 5}, {"key": "expectedCommit", "type": "string", "value": COMMIT}]},
                "credentials": {"business_mysql": {"username": live_env.get("SPRING_DATASOURCE_USERNAME", "root"), "password": live_env.get("SPRING_DATASOURCE_PASSWORD", live_env.get("MYSQL_PASSWORD", live_env.get("MYSQL_ROOT_PASSWORD", ""))), "clear": False}}}
            saved_context = api(base + "/contexts", "PUT", context_body); write(out / "saved-context.json", saved_context)
            context = {"repository": {"repositoryKey": scope["key"], "modulePaths": ["code-intelligence"], "branch": "self-validation", "commitId": COMMIT}, "environment": "native-eval", "model": model["name"]}
            chat_id = str(uuid.uuid4()); session = api(base + "/agent/sessions", "POST", {"id": chat_id, "title": "全新场景：真实任务 SQL 与 Redis 验证", "context": context})
            report["designSessionId"] = chat_id; write(out / "created-session.json", session)
            goal = """从零新建且只生成 1 个正常测试用例：GET /api/analysis/tasks/{taskId} 查询已配置环境变量 analysisTaskId 指定的已完成任务。不要复用旧流程，不生成额外异常用例，不创建或修改业务任务。读取固定版本源码和实体，HTTP 200、success=true、data.status=COMPLETED；提取当前响应 data.id 为普通整数变量 task.id。
仅执行一次该 HTTP GET；三条 DATASTORE_VERIFY 都放进同一个 call.checks，利用该 call 的 task.id 输出。数据验证是该调用的检查项，不是新的 HTTP 调用；不要为每条数据断言新增或重复 GET 步骤。必须有三条可执行 DATASTORE_VERIFY（不能仅写在描述）：
1. business_mysql：analysis_task 按 id=当前 task.id 且 commit_id=环境 expectedCommit 过滤，COUNT 预期为数字 1。
2. task_cache：GET octopus:analysis-task:self-validation:{task.id}，完整响应 JSON 的 data.status 预期为字符串 COMPLETED。
3. task_cache：同一个 key 的 TTL 必须大于数字 0。
连接、变量与缓存结构说明均已保存在 native-eval/code-intelligence 环境。已有实际环境核验：本地入口 GET 无需鉴权，analysisTaskId=5 的 status=COMPLETED 且 commitId=expectedCommit。适配层每次冷 GET 会写入完整 JSON 并设置 TTL；因此不需要预先造缓存。只检查 TTL>0，不要求上限。缓存是测试环境已确认的适配层契约，原代码不包含 Redis 并非结构缺失；请保留这一来源区别。不要自行变更连接、增加不存在的环境变量或把数据断言改成 HTTP 断言。无需探测，先交付可审阅的新草稿，随后由调用方确认并执行。"""
            write(out / "goal.json", {"goal": goal, "context": context})
            api(base + f"/agent/sessions/{chat_id}/messages", "POST", {"requestId": uuid.uuid4().hex, "revision": session["revision"], "content": goal, "context": context, "documents": [], "builtinTask": "GENERATE_CASES"})
            session = wait_chat(base, chat_id, out / "design")
            drafts = session.get("drafts") or ([session["draft"]] if session.get("draft") else [])
            if len(drafts) != 1: raise RuntimeError(f"Expected exactly one new candidate, received {len(drafts)}")
            candidate = drafts[0]; flow = candidate["flow"]
            for op in candidate["operations"]:
                if op["method"] != "GET" or op["path"] != "/api/analysis/tasks/{taskId}": raise RuntimeError("Generated API exceeds authorized read-only scope")
            checks = [a for point in flow["testPoints"] for checks in point["assertions"].values() for a in checks if a["kind"] == "DATASTORE_VERIFY"]
            kinds = [a["expected"]["kind"] for a in checks]
            if kinds.count("SQL") != 1 or kinds.count("REDIS") != 2: raise RuntimeError(f"Missing requested datastore assertions: {kinds}")
            sql = next(a["expected"] for a in checks if a["expected"]["kind"] == "SQL")
            if sql["sql"]["count"] is not True or sql["expect"]["value"] != {"source": "literal", "value": 1}: raise RuntimeError("COUNT expectation is not numeric one")
            write(out / "reviewed-candidate.json", candidate)
            session = api(base + f"/agent/sessions/{chat_id}/apply", "POST", {"revision": session["revision"], "taskId": flow["flowId"]})
            applied = session["applied"]; write(out / "saved-flow.json", applied)
            definition = applied["definition"]; flow_id, revision = definition["flowId"], definition["revision"]
            confirmed = api(base + f"/flows/{flow_id}/{revision}/decision", "POST", {"expectedHash": applied["hash"], "accept": True}); write(out / "confirmed-flow.json", confirmed)
            scenario = api(base + "/scenarios", "POST", {"flowId": flow_id, "flowRevision": revision, "testPointId": definition["testPoints"][0]["id"], "changeEvidenceRefs": []}); write(out / "created-scenario.json", scenario)
            scenario_id = scenario["id"]; report["flowId"], report["scenarioId"] = flow_id, scenario_id
            ir = api(base + f"/scenarios/{scenario_id}/ir"); write(out / "frozen-ir.json", ir)
            if not {"verify.sql", "verify.redis"}.issubset(ir["requiresCapabilities"]): raise RuntimeError("Saved scenario lost datastore capabilities")
            results = []
            for variant, expected in [("REFERENCE", "PASS"), ("STALE_STATUS", "FAIL"), ("MISSING", "FAIL")]:
                cache.reset(variant); execution_context = {**context, "flowId": flow_id, "flowRevision": revision, "scenarioId": scenario_id, "testPointId": definition["testPoints"][0]["id"]}
                execution_id = str(uuid.uuid4()); session = api(base + "/agent/sessions", "POST", {"id": execution_id, "title": "执行新场景 / " + variant, "context": execution_context})
                api(base + f"/agent/sessions/{execution_id}/messages", "POST", {"requestId": uuid.uuid4().hex, "revision": session["revision"], "content": "运行所选已确认场景并读取完整验证证据，不修改场景、查询或预期。", "context": execution_context, "documents": [], "builtinTask": "RUN_SCENARIO"})
                session = wait_chat(base, execution_id, out / "runs" / variant, expected_wait=True)
                task = next(t for t in session["turns"][-1]["tasks"] if t["plan"]["action"] == "RUN_SCENARIO")
                # User explicitly requested execution. Approve this concrete saved scenario and environment.
                api(base + f"/agent/sessions/{execution_id}/commands/execute", "POST", {"revision": session["revision"], "taskId": task["id"]})
                session = wait_chat(base, execution_id, out / "runs" / variant)
                task = next(t for t in session["turns"][-1]["tasks"] if t["plan"]["action"] == "RUN_SCENARIO")
                run = api(base + "/runs/" + task["childId"]); state = cache.snapshot(); write(out / "runs" / variant / "run.json", run); write(out / "runs" / variant / "cache.json", state)
                if run["verdict"] != expected: raise RuntimeError(f"{variant}: expected {expected}, got {run['verdict']}")
                evidence = json.loads(run["reportJson"])
                if variant != "REFERENCE" and not any(s["responseCode"] == "VERIFY_MISMATCH" and s["label"].startswith("verify:") for s in evidence["samples"]): raise RuntimeError("Failure was not datastore mismatch")
                if variant == "STALE_STATUS" and state["payload"]["data"]["status"] != "PENDING": raise RuntimeError("Fault did not activate")
                if variant == "MISSING" and state["payload"] is not None: raise RuntimeError("Missing-cache fault did not activate")
                if api(base + f"/scenarios/{scenario_id}/ir") != ir: raise RuntimeError("Scenario changed between runs")
                results.append({"variant": variant, "agentSessionId": execution_id, "runId": run["id"], "verdict": run["verdict"]}); print("EXECUTED", results[-1], flush=True)
            report["runs"] = results
            after = api("http://127.0.0.1:8080/api/analysis/tasks/5"); write(out / "business-after.json", after)
            if before != after: raise RuntimeError("Business task changed")
            report.update({"status": "COMPLETED", "businessTaskUnchanged": True, "datastoreAssertions": kinds})
    except (OSError, ValueError, RuntimeError, KeyError, StopIteration, subprocess.SubprocessError) as error:
        report["error"] = str(error)
    finally:
        for name, process in reversed(processes):
            (out / f"stop-{name}-server").touch()
            try: process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.terminate()
                try: process.wait(timeout=5)
                except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=5)
            report[name + "ServerStopped"] = process.poll() is not None
        if cache: cache.close()
        report["cleanup"] = []
        for container in reversed(containers):
            try: command([args.runtime, "rm", "-f", container], timeout=30); report["cleanup"].append({"container": container, "removed": True})
            except (OSError, subprocess.SubprocessError): report["cleanup"].append({"container": container, "removed": False}); report["status"] = "INCOMPLETE"
        calls = [json.loads(p.read_text()) for p in sorted((out / "model-calls").glob("*.json"))]
        report["modelCalls"] = len(calls)
        report["usage"] = {"promptTokens": sum(c.get("response", {}).get("promptTokens", 0) for c in calls), "completionTokens": sum(c.get("response", {}).get("completionTokens", 0) for c in calls)}
        report["evidenceSha256"] = {str(p.relative_to(out)): digest(p) for p in sorted(out.rglob("*")) if p.is_file()}
        write(out / "report.json", report)
    print(json.dumps({k: v for k, v in report.items() if k != "evidenceSha256"}, ensure_ascii=False), flush=True)
    return 0 if report["status"] == "COMPLETED" else 1


if __name__ == "__main__": raise SystemExit(main())
