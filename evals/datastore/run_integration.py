#!/usr/bin/env python3
"""Fixed model responses through native SQL/Redis generation and real disposable JMeter IO."""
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
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
TEST = "io.yuan.octopus.scenario.testing.SqlRedisGenerationIntegrationTest"
EXPECTED = {
    "reference": "PASS", "redis-hash-semantics": "PASS",
    "sql-not-written": "FAIL", "duplicate": "FAIL", "stale-cache": "FAIL",
    "ttl-no-expiry": "FAIL", "ttl-missing": "FAIL", "bad-credentials": "INCONCLUSIVE",
    "weak-sql-wrong-entity": "PASS", "strong-sql-wrong-entity": "FAIL",
}


def command(args, *, env=None, log=None, timeout=600):
    if log:
        with log.open("w") as stream:
            subprocess.run(args, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT,
                           check=True, timeout=timeout)
        return ""
    return subprocess.run(args, cwd=ROOT, env=env, capture_output=True, text=True,
                          check=True, timeout=timeout).stdout.strip()


def port(runtime, name, internal):
    address = command([runtime, "port", name, f"{internal}/tcp"], timeout=15)
    host, number = address.rsplit(":", 1)
    if host != "127.0.0.1" or not 1024 < int(number) <= 65535 or int(number) in (3306, 6379):
        raise ValueError(f"Fixture must use a random loopback port: {address}")
    return number


def wait_ready(runtime, name, probe):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        try:
            if "1" == command([runtime, "exec", name, *probe], timeout=10):
                return
        except (subprocess.SubprocessError, OSError):
            pass
        time.sleep(1)
    raise RuntimeError(f"Disposable fixture did not become ready: {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", choices=("podman", "docker"), default="podman")
    parser.add_argument("--jmeter-home", type=Path, default=ROOT / "data/tools/apache-jmeter-5.6.3")
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    token = uuid.uuid4().hex[:12]
    out = (args.out or ROOT / "evals/agent/results" / f"datastore-{token}").resolve()
    out.mkdir(parents=True, exist_ok=False)
    report = {"version": "datastore-native-v1", "model": "FIXED_RESPONSE",
              "scope": "NATIVE_GENERATION_AND_REAL_EXECUTION", "status": "FAIL",
              "startedAt": dt.datetime.now(dt.timezone.utc).isoformat(), "experiments": {}, "cleanup": []}
    containers = []
    temporary = None
    try:
        if not (args.jmeter_home / "bin/jmeter").is_file():
            raise ValueError("--jmeter-home must point to an installed JMeter; it will be copied, never modified")
        command([args.runtime, "info"], timeout=30)
        command([str(ROOT / "gradlew"), ":octopus-jmeter-ext:distribution", "--console=plain"], log=out / "build.log")
        temporary = tempfile.TemporaryDirectory(prefix="octopus-datastore-")
        jmeter = Path(temporary.name) / "jmeter"
        shutil.copytree(args.jmeter_home, jmeter)
        shutil.copytree(ROOT / "octopus-jmeter-ext/build/jmeter-extension", jmeter, dirs_exist_ok=True)
        mysql, redis = f"octopus-eval-mysql-{token}", f"octopus-eval-redis-{token}"
        for name, image, options, invocation in (
            (mysql, "docker.io/library/mysql:8.4", ["-e", "MYSQL_ALLOW_EMPTY_PASSWORD=yes", "-e", "MYSQL_DATABASE=verification", "-p", "127.0.0.1::3306"], ["--skip-log-bin"]),
            (redis, "docker.io/library/redis:7-alpine", ["-p", "127.0.0.1::6379"], ["redis-server", "--save", "", "--appendonly", "no"]),
        ):
            containers.append(name)
            command([args.runtime, "run", "-d", "--rm", "--name", name, *options, image, *invocation], timeout=180)
        wait_ready(args.runtime, mysql, ["mysql", "-uroot", "-Nse", "SELECT 1"])
        wait_ready(args.runtime, redis, ["redis-cli", "ECHO", "1"])
        report["images"] = {name: json.loads(command([args.runtime, "inspect", name]))[0]["Image"] for name in containers}
        env = {**os.environ, "OCTOPUS_SQL_REDIS_FIXTURES": "true",
               "OCTOPUS_DATASTORE_MYSQL_PORT": port(args.runtime, mysql, 3306),
               "OCTOPUS_DATASTORE_REDIS_PORT": port(args.runtime, redis, 6379),
               "OCTOPUS_DATASTORE_EVIDENCE_DIR": str(out / "evidence"), "JMETER_HOME": str(jmeter)}
        # Explicitly disable task caching: external fixture state is not a Gradle task input.
        init = Path(temporary.name) / "uncached.gradle"
        init.write_text("gradle.projectsEvaluated { gradle.rootProject.project(':octopus-scenario-runner').tasks.named('test') { outputs.upToDateWhen { false } } }\n")
        command([str(ROOT / "gradlew"), "-I", str(init), ":octopus-scenario-runner:test", "--tests", TEST,
                 "--no-build-cache", "--console=plain"], env=env, log=out / "integration.log")
        xml = ROOT / "octopus-scenario-runner/build/test-results/test" / f"TEST-{TEST}.xml"
        shutil.copy2(xml, out / "junit.xml")
        suite = ET.parse(xml).getroot()
        report["junit"] = suite.attrib
        if any(int(suite.get(k, 0)) for k in ("failures", "errors", "skipped")) or int(suite.get("tests", 0)) != 8:
            raise ValueError("All eight native integration tests must execute and pass; skipped tests are not evidence")
        if {p.stem for p in (out / "evidence").glob("*.json")} != EXPECTED.keys():
            raise ValueError("Missing or unexpected experiment evidence")
        for name, expected in EXPECTED.items():
            evidence = json.loads((out / "evidence" / f"{name}.json").read_text())
            result = evidence["result"]
            if evidence["model"] != "FIXED_RESPONSE" or result["verdict"] != expected:
                raise ValueError(f"Unexpected result for {name}: {result['verdict']}")
            if sum(s["label"] == "step:pay" for s in result["samples"]) != 1:
                raise ValueError(f"Mixed or incomplete execution evidence for {name}")
            report["experiments"][name] = {"expected": expected, "actual": result["verdict"],
                "samples": len(result["samples"]), "evidence": f"evidence/{name}.json"}
        report["status"] = "PASS"
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError, ET.ParseError) as exc:
        report["error"] = str(exc)
    finally:
        for name in reversed(containers):
            try:
                command([args.runtime, "rm", "-f", name], timeout=30)
                report["cleanup"].append({"container": name, "removed": True})
            except (OSError, subprocess.SubprocessError) as exc:
                report["cleanup"].append({"container": name, "removed": False, "error": str(exc)})
                report["status"] = "FAIL"
        if temporary:
            temporary.cleanup()
        report["evidenceSha256"] = {str(p.relative_to(out)): hashlib.sha256(p.read_bytes()).hexdigest()
                                    for p in sorted(out.rglob("*")) if p.is_file()}
        (out / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        rows = ["# SQL / Redis 原生验证", "", f"结果：{report['status']}。模型响应固定；数据库、Redis 和 JMeter 均实际执行。", "",
                "| 场景 | 预期业务结论 | 实际结论 |", "| --- | --- | --- |"]
        rows += [f"| {name} | {item['expected']} | {item['actual']} |" for name, item in report["experiments"].items()]
        if "error" in report:
            rows += ["", f"运行错误：{report['error']}"]
        rows += ["", "缺陷场景 FAIL 表示断言检出了缺陷；连接故障 INCONCLUSIVE 不算检出。弱查询 PASS 是预期的无效断言对照，不是能力通过。", "", "这不是在线 LLM 的生成成功率或业务覆盖率。完整证据、镜像标识、JUnit 结果和清理状态见 report.json。", ""]
        (out / "report.md").write_text("\n".join(rows))
    print(f"{report['status']}: {out / 'report.md'}")
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
