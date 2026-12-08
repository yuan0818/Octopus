#!/usr/bin/env python3
"""Run one real-model query-generation pilot without changing running Octopus services."""
import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request
import uuid

from run_integration import ROOT, command, port, wait_ready
from live_scoring import score

TEST = "io.yuan.octopus.scenario.testing.DatastoreLiveEvaluationTest"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def registry_environment(container):
    """Reuse just the authorized local registry credentials, only in the child environment."""
    info = json.loads(command(["docker", "inspect", container], timeout=15))[0]
    env = dict(item.split("=", 1) for item in info["Config"]["Env"] if "=" in item)
    database = urllib.parse.urlsplit(env["SPRING_DATASOURCE_URL"].removeprefix("jdbc:")).path.strip("/")
    if not database.replace("_", "").isalnum():
        raise ValueError("Unexpected model registry database name")
    return {"OCTOPUS_LIVE_REGISTRY_URL": f"jdbc:mysql://127.0.0.1:3306/{database}?sslMode=DISABLED&allowPublicKeyRetrieval=true",
            "OCTOPUS_LIVE_REGISTRY_USER": env.get("SPRING_DATASOURCE_USERNAME", "root"),
            "OCTOPUS_LIVE_REGISTRY_PASSWORD": env.get("SPRING_DATASOURCE_PASSWORD", env.get("MYSQL_PASSWORD", env.get("MYSQL_ROOT_PASSWORD", ""))),
            "OCTOPUS_ENCRYPTION_KEY": env["OCTOPUS_ENCRYPTION_KEY"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model")
    parser.add_argument("--registry-container", default="octopus-review-agent")
    parser.add_argument("--runtime", choices=("podman", "docker"), default="podman")
    parser.add_argument("--jmeter-home", type=Path, default=ROOT / "data/tools/apache-jmeter-5.6.3")
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    token = uuid.uuid4().hex[:12]
    out = (args.out or ROOT / "evals/agent/results" / f"datastore-live-{token}").resolve()
    out.mkdir(parents=True, exist_ok=False)
    corpus_path = ROOT / "evals/datastore/live_cases.json"
    corpus = json.loads(corpus_path.read_text())
    shutil.copy2(corpus_path, out / "frozen-corpus.json")
    report = {"version": corpus["version"], "status": "INCOMPLETE", "origin": "LIVE_LLM",
              "scope": "native verification generation -> design -> IR -> real JMeter/MySQL/Redis",
              "startedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "attemptsPerTask": 1,
              "corpusSha256": digest(corpus_path), "cleanup": []}
    containers = []
    server = None
    temporary = None
    try:
        with urllib.request.urlopen("http://127.0.0.1:8083/api/business-flow/models", timeout=10) as response:
            models = json.load(response)
        selected = next(m for m in models if args.model is None or m["name"] == args.model)
        report["configuredModel"] = selected
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        if not java.is_file() or not (args.jmeter_home / "bin/jmeter").is_file():
            raise ValueError("JDK 21 and installed JMeter are required")
        credentials = registry_environment(args.registry_container)
        temporary = tempfile.TemporaryDirectory(prefix="octopus-live-datastore-")
        bootstrap = Path(temporary.name)
        base_env = {**os.environ, "OCTOPUS_LIVE_BOOTSTRAP": str(bootstrap), "OCTOPUS_LIVE_OUTPUT": str(out), "OCTOPUS_LIVE_MODEL": selected["name"]}
        init = bootstrap / "live.gradle"
        init.write_text("""gradle.projectsEvaluated {
    [':octopus-review-agent', ':octopus-scenario-runner'].each { name ->
        def p = gradle.rootProject.project(name)
        p.tasks.register('liveEvaluationClasspath') {
            dependsOn p.tasks.named('testClasses')
            doLast { new File(System.getenv('OCTOPUS_LIVE_BOOTSTRAP'), p.name + '.classpath').text = p.sourceSets.test.runtimeClasspath.asPath }
        }
    }
    gradle.rootProject.project(':octopus-scenario-runner').tasks.named('test') {
        outputs.upToDateWhen { false }
        reports.junitXml.outputLocation = file(System.getenv('OCTOPUS_LIVE_OUTPUT') + '/junit')
    }
}
""")
        command([str(ROOT / "gradlew"), "-I", str(init), ":octopus-review-agent:liveEvaluationClasspath", ":octopus-scenario-runner:liveEvaluationClasspath", ":octopus-jmeter-ext:distribution", "--console=plain"], env=base_env, log=out / "build.log")
        jmeter = bootstrap / "jmeter"
        shutil.copytree(args.jmeter_home, jmeter)
        shutil.copytree(ROOT / "octopus-jmeter-ext/build/jmeter-extension", jmeter, dirs_exist_ok=True)
        mysql, redis = f"octopus-live-mysql-{token}", f"octopus-live-redis-{token}"
        for name, image, options, invocation in (
            (mysql, "docker.io/library/mysql:8.4", ["-e", "MYSQL_ALLOW_EMPTY_PASSWORD=yes", "-e", "MYSQL_DATABASE=verification", "-p", "127.0.0.1::3306"], ["--skip-log-bin"]),
            (redis, "docker.io/library/redis:7-alpine", ["-p", "127.0.0.1::6379"], ["redis-server", "--save", "", "--appendonly", "no"]),
        ):
            containers.append(name)
            command([args.runtime, "run", "-d", "--rm", "--name", name, *options, image, *invocation], timeout=180)
        wait_ready(args.runtime, mysql, ["mysql", "-uroot", "-Nse", "SELECT 1"])
        wait_ready(args.runtime, redis, ["redis-cli", "ECHO", "1"])
        report["images"] = {name: json.loads(command([args.runtime, "inspect", name]))[0]["Image"] for name in containers}
        paths = [ROOT / "evals/datastore" / p for p in ("live_cases.json", "live_scoring.py", "run_live.py")]
        for module in ("octopus-review-agent", "octopus-scenario-runner", "octopus-jmeter-ext", "octopus-infra/infra-common"):
            paths += list((ROOT / module / "src").rglob("*.java"))
        report["sourceSha256"] = {str(p.relative_to(ROOT)): digest(p) for p in sorted(paths)}
        report["gitCommit"] = command(["git", "rev-parse", "HEAD"])
        with (out / "model-server.log").open("w") as log:
            server = subprocess.Popen([str(java), "-cp", (bootstrap / "octopus-review-agent.classpath").read_text(), "io.yuan.octopus.review.service.DatastoreLiveModelServer"], cwd=ROOT, env={**base_env, **credentials}, stdout=log, stderr=subprocess.STDOUT)
        del credentials
        deadline = time.monotonic() + 60
        while not (out / "model-server.json").exists():
            if server.poll() is not None or time.monotonic() > deadline:
                raise RuntimeError("Current-source model service failed to start; see model-server.log")
            time.sleep(.25)
        service = json.loads((out / "model-server.json").read_text())
        env = {**base_env, "OCTOPUS_DATASTORE_LIVE": "true", "OCTOPUS_LIVE_MODEL_URL": service["url"], "OCTOPUS_LIVE_CORPUS": str(out / "frozen-corpus.json"),
               "OCTOPUS_DATASTORE_MYSQL_PORT": port(args.runtime, mysql, 3306), "OCTOPUS_DATASTORE_REDIS_PORT": port(args.runtime, redis, 6379), "JMETER_HOME": str(jmeter)}
        command([str(ROOT / "gradlew"), "-I", str(init), ":octopus-scenario-runner:test", "--tests", TEST, "--no-build-cache", "--console=plain"], env=env, log=out / "execution.log", timeout=3600)
        if not (out / "measurement-complete.json").exists():
            raise RuntimeError("Evaluation did not execute; skipped JUnit tests cannot count as a measurement")
        report["status"] = "COMPLETED"
    except (OSError, ValueError, RuntimeError, KeyError, StopIteration, subprocess.SubprocessError) as error:
        report["error"] = str(error)
    finally:
        (out / "stop-model-server").touch()
        if server:
            try:
                server.wait(timeout=10)
            except subprocess.TimeoutExpired:
                server.terminate()
                try:
                    server.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait(timeout=5)
            report["modelServerStopped"] = server.poll() is not None
        for name in reversed(containers):
            try:
                command([args.runtime, "rm", "-f", name], timeout=30)
                report["cleanup"].append({"container": name, "removed": True})
            except (OSError, subprocess.SubprocessError):
                report["cleanup"].append({"container": name, "removed": False})
                report["status"] = "INCOMPLETE"
        if temporary:
            temporary.cleanup()
        report.update(score(out, corpus))
        calls = [json.loads(p.read_text()) for p in sorted((out / "model-calls").glob("*.json"))]
        report["usage"] = {"calls": len(calls), "successfulCalls": sum("response" in c for c in calls),
                           "promptTokens": sum(c.get("response", {}).get("promptTokens", 0) for c in calls),
                           "completionTokens": sum(c.get("response", {}).get("completionTokens", 0) for c in calls), "cost": None}
        report["evidenceSha256"] = {str(p.relative_to(out)): digest(p) for p in sorted(out.rglob("*")) if p.is_file()}
        (out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        lines = ["# 真实 LLM SQL / Redis 查询测评", "", f"状态：{report['status']}；配置模型：{report.get('configuredModel', {}).get('name', 'unknown')}；每任务首轮生成一次，无格式修复或重试。", "",
                 "| 范围 | 原生接受计划 | 生成语义正确且正确态通过 | 正确态误报 | 检出缺陷 / 固定缺陷场景 |", "| --- | --- | --- | --- | --- |"]
        for kind, m in [("SQL", report["byKind"]["SQL"]), ("Redis", report["byKind"]["REDIS"]), ("总计", report["overall"])]:
            lines.append(f"| {kind} | {m['acceptedPlans']}/{m['tasks']} | {m['generationCorrect']}/{m['tasks']} | {m['referenceFalsePositive']}/{m['tasks']} | {m['detected']}/{m['validFaults']} |")
        a = report["abstention"]
        lines += ["", f"信息不足的正确澄清：{a['correct']}/{a['tasks']}。", "", "生成准确率要求独立语义规则、业务对象关联、原生编译和正确态真实执行全部通过。缺陷检出要求同一冻结候选正确态通过，已触发有效缺陷且实际 verify 样本为 VERIFY_MISMATCH；连接故障、缺失候选和未执行不算检出，仍保留在固定分母中。", "",
                  "这是 14 个受控任务的一轮试验，包含预先固定的 HTTP 步骤和业务结构，不代表完整自主源码探索或生产缺陷召回；没有多次采样稳定性结论。模型名称来自当前注册配置，原生 adapter 不保留供应商返回的底层模型标识。费用未知；输入输出 tokens 来自实际 provider 响应。", "",
                  "## 未通过项", ""]
        for trial in report["trials"]:
            issues = trial.get("semanticIssues", [])
            missed = [f"{f['variant']}={f['status']}" for f in trial["faults"] if f["status"] != "DETECTED"]
            if issues or missed or trial.get("generationError") or trial.get("correctAbstention") is False:
                lines.append(f"- {trial['id']}：" + "; ".join(issues + missed + ([trial["generationError"]] if trial.get("generationError") else [])))
        if "error" in report:
            lines += ["", f"执行错误：{report['error']}"]
        (out / "report.md").write_text("\n".join(lines) + "\n")
    print(f"{report['status']}: {out / 'report.md'}")
    print(json.dumps(report["overall"], ensure_ascii=False))
    return 0 if report["status"] == "COMPLETED" else 1


if __name__ == "__main__":
    raise SystemExit(main())
