#!/usr/bin/env python3
"""Read-only evaluation of saved Octopus business cases with the configured real LLM.

Requires the local Octopus stack and JDK 21. Does not update saved cases, services,
or database rows. Credentials stay in child-process environment, never artifacts.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import urllib.request
import uuid

from run_integration import ROOT, command, port, wait_ready
from run_live import registry_environment, digest

BASE = "http://127.0.0.1:8086/api/business-testing"
TEST = "io.yuan.octopus.scenario.testing.DatastoreBusinessEvaluationTest"
FLOWS = {
    "detail": "design_c63457d818e34d8cbf5ae10bb70156dd",
    "missing": "design_45f6264f64ed4f3dae1742628979c848",
    "chain": "octopus_self_validation_1m_20261204",
}


def get(url):
    with urllib.request.urlopen(url, timeout=30) as response:
        return json.load(response)


def write(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--redis-cache", action="store_true", help="Evaluate an isolated Redis cache in front of the real task API")
    parser.add_argument("--runtime", choices=("podman", "docker"), default="podman")
    args = parser.parse_args()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=False)
    report = {"status": "INCOMPLETE", "modelOrigin": "LIVE_LLM", "businessWrites": False,
              "redis": "NOT_MEASURED_NO_BUSINESS_CASE", "nativeNeo4j": "UNSUPPORTED"}
    source_paths = [ROOT / "evals/datastore/run_business.py",
                    ROOT / "octopus-scenario-runner/src/test/java/io/yuan/octopus/scenario/testing/DatastoreBusinessEvaluationTest.java",
                    ROOT / "octopus-scenario-runner/src/test/java/io/yuan/octopus/scenario/testing/RedisBusinessEvaluationTest.java"]
    for module in ("octopus-review-agent", "octopus-scenario-runner", "octopus-jmeter-ext"):
        source_paths.extend((ROOT / module / "src/main").rglob("*.java"))
    report["sourceSha256"] = {str(p.relative_to(ROOT)): digest(p) for p in sorted(source_paths)}
    server = None
    containers = []
    try:
        flows = get(BASE + "/flows")
        for name, flow_id in FLOWS.items():
            record = next(x for x in flows if x["definition"]["flowId"] == flow_id)
            if record["status"] != "CONFIRMED":
                raise ValueError("Business case is not confirmed")
            write(out / f"{name}-flow.json", record)
        write(out / "operations.json", get(BASE + "/operations"))
        task = get("http://127.0.0.1:8080/api/analysis/tasks/5")
        if task["data"]["status"] != "COMPLETED" or len(task["data"]["steps"]) != 2:
            raise ValueError("Saved business case prerequisite no longer holds")
        write(out / "task-before.json", task)
        write(out / "capabilities.json", get(BASE + "/capabilities"))
        model = get("http://127.0.0.1:8083/api/business-flow/models")[0]
        report["configuredModel"] = model
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        credentials = registry_environment("octopus-review-agent")
        # The API datasource can differ from the model registry. Read it separately.
        info = json.loads(command(["docker", "inspect", "octopus-api"]))[0]
        deployed = dict(x.split("=", 1) for x in info["Config"]["Env"] if "=" in x)
        import urllib.parse
        database = urllib.parse.urlsplit(deployed["SPRING_DATASOURCE_URL"].removeprefix("jdbc:")).path.strip("/")
        if not database.replace("_", "").isalnum():
            raise ValueError("Unexpected business database name")
        business_env = {"OCTOPUS_BUSINESS_DB": database,
                        "OCTOPUS_BUSINESS_USER": deployed.get("SPRING_DATASOURCE_USERNAME", "root"),
                        "OCTOPUS_BUSINESS_PASSWORD": deployed.get("SPRING_DATASOURCE_PASSWORD", deployed.get("MYSQL_PASSWORD", deployed.get("MYSQL_ROOT_PASSWORD", "")))}
        report["businessDatabase"] = database
        report["deployedImage"] = info["Config"]["Image"]
        with tempfile.TemporaryDirectory(prefix="octopus-business-eval-") as temporary:
            bootstrap = Path(temporary)
            env = {**os.environ, "OCTOPUS_LIVE_BOOTSTRAP": str(bootstrap), "OCTOPUS_LIVE_OUTPUT": str(out),
                   "OCTOPUS_LIVE_MODEL": model["name"], "OCTOPUS_BUSINESS_LIVE": "true"}
            if args.redis_cache:
                redis = "octopus-business-redis-" + uuid.uuid4().hex[:12]
                containers.append(redis)
                command([args.runtime, "run", "-d", "--rm", "--name", redis, "-p", "127.0.0.1::6379",
                         "docker.io/library/redis:7-alpine", "redis-server", "--save", "", "--appendonly", "no"], timeout=180)
                wait_ready(args.runtime, redis, ["redis-cli", "ECHO", "1"])
                env.update({"OCTOPUS_REDIS_BUSINESS": "true", "OCTOPUS_DATASTORE_REDIS_PORT": port(args.runtime, redis, 6379)})
                report["redis"] = "REAL_OCTOPUS_API_WITH_ISOLATED_TEST_CACHE"
                report["redisImage"] = json.loads(command([args.runtime, "inspect", redis]))[0]["Image"]
            init = bootstrap / "business.gradle"
            init.write_text("""gradle.projectsEvaluated {
  [':octopus-review-agent', ':octopus-scenario-runner'].each { name ->
    def p = gradle.rootProject.project(name)
    p.tasks.register('businessEvaluationClasspath') {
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
            command([str(ROOT / "gradlew"), "-I", str(init), ":octopus-review-agent:businessEvaluationClasspath",
                     ":octopus-scenario-runner:businessEvaluationClasspath", ":octopus-jmeter-ext:distribution", "--console=plain"], env=env, log=out / "build.log")
            jmeter = bootstrap / "jmeter"
            shutil.copytree(ROOT / "data/tools/apache-jmeter-5.6.3", jmeter)
            shutil.copytree(ROOT / "octopus-jmeter-ext/build/jmeter-extension", jmeter, dirs_exist_ok=True)
            with (out / "model-server.log").open("w") as log:
                server = subprocess.Popen([str(java), "-cp", (bootstrap / "octopus-review-agent.classpath").read_text(),
                                           "io.yuan.octopus.review.service.DatastoreLiveModelServer"], cwd=ROOT,
                                          env={**env, **credentials}, stdout=log, stderr=subprocess.STDOUT)
            del credentials
            deadline = time.monotonic() + 60
            service = None
            while service is None:
                if server.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError("Model service did not start")
                try:
                    candidate = json.loads((out / "model-server.json").read_text())
                    if candidate.get("url"):
                        service = candidate
                except (FileNotFoundError, json.JSONDecodeError):
                    pass  # File creation can precede the completed readiness write.
                if service is not None:
                    break
                time.sleep(.25)
            test = "io.yuan.octopus.scenario.testing.RedisBusinessEvaluationTest" if args.redis_cache else TEST
            command([str(ROOT / "gradlew"), "-I", str(init), ":octopus-scenario-runner:test", "--tests", test,
                     "--no-build-cache", "--console=plain"], env={**env, **({} if args.redis_cache else business_env), "JMETER_HOME": str(jmeter),
                     "OCTOPUS_LIVE_MODEL_URL": service["url"]}, log=out / "execution.log", timeout=1800)
            if not (out / "measurement-complete.json").exists():
                raise RuntimeError("Measurement was skipped or incomplete")
            report.update(json.loads((out / "measurement-complete.json").read_text()))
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
        report["cleanup"] = []
        for container in reversed(containers):
            try:
                command([args.runtime, "rm", "-f", container], timeout=30)
                report["cleanup"].append({"container": container, "removed": True})
            except (OSError, subprocess.SubprocessError):
                report["cleanup"].append({"container": container, "removed": False})
                report["status"] = "INCOMPLETE"
        calls = [json.loads(p.read_text()) for p in sorted((out / "model-calls").glob("*.json"))]
        report["usage"] = {"calls": len(calls), "promptTokens": sum(c.get("response", {}).get("promptTokens", 0) for c in calls),
                           "completionTokens": sum(c.get("response", {}).get("completionTokens", 0) for c in calls)}
        report["evidenceSha256"] = {str(p.relative_to(out)): digest(p) for p in sorted(out.rglob("*")) if p.is_file()}
        write(out / "report.json", report)
    print(json.dumps({k: v for k, v in report.items() if k not in {"evidenceSha256", "sourceSha256"}}, ensure_ascii=False))
    return 0 if report["status"] == "COMPLETED" else 1


if __name__ == "__main__":
    raise SystemExit(main())
