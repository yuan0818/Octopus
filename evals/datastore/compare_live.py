#!/usr/bin/env python3
"""Compare paired live rounds only when task, evaluator, runtime and generation budgets agree."""
import argparse
import hashlib
import json
from pathlib import Path

ALLOWED_CHANGES = {
    "octopus-review-agent/src/main/java/io/yuan/octopus/review/service/BusinessFlowSuggestionService.java",
    "octopus-review-agent/src/main/java/io/yuan/octopus/review/service/VerificationOutputSchemas.java",
    "octopus-review-agent/src/test/java/io/yuan/octopus/review/service/VerificationOutputSchemasTest.java",
    "octopus-review-agent/src/test/java/io/yuan/octopus/review/service/DatastoreLiveModelServer.java",
    "octopus-scenario-runner/src/test/java/io/yuan/octopus/scenario/testing/VerificationControllerTest.java",
}


def read(path):
    return json.loads(path.read_text())


def require(condition, message):
    if not condition:
        raise ValueError(message)


def inspect_round(folder):
    report = read(folder / "report.json")
    require(report["status"] == "COMPLETED" and report["origin"] == "LIVE_LLM", "Only completed live rounds can be compared")
    require(hashlib.sha256((folder / "frozen-corpus.json").read_bytes()).hexdigest() == report["corpusSha256"], "Frozen corpus changed")
    for path, expected in report["evidenceSha256"].items():
        require(hashlib.sha256((folder / path).read_bytes()).hexdigest() == expected, "Changed evidence: " + path)
    corpus = read(folder / "frozen-corpus.json")
    calls = [read(p) for p in sorted((folder / "model-calls").glob("*.json"))]
    require(len(calls) == len(corpus["cases"]), "Each planned task must have exactly one recorded model call")
    bindings = {}
    executions = 0
    controls = []
    for task in corpus["cases"]:
        trial = folder / "trials" / task["id"]
        generation = read(trial / "generation.json")
        sequence = generation["modelCallSequence"]
        require(type(sequence) in (int, float) and int(sequence) == sequence and 1 <= sequence <= len(calls), "Invalid model-call sequence")
        call = read(folder / "model-calls" / f"{int(sequence):02d}.json")
        require(call["sequence"] not in bindings, "Model call reused between tasks")
        bindings[call["sequence"]] = task["id"]
        if "suggestion" in generation:
            raw = json.loads(call["response"]["content"])
            require(raw["plan"] == generation["suggestion"]["plan"], "Model plan was changed after generation: " + task["id"])
        for path in (trial / "runs").glob("*/evidence.json"):
            evidence = read(path)
            frozen = read(trial / "frozen.json")
            require(evidence["candidateHash"] == frozen["planHash"] == generation["planHash"], "Candidate changed between variants")
            require(evidence["httpObserved"], "Missing fixture HTTP evidence")
            executions += 1
            if evidence["variant"] == "INFRASTRUCTURE":
                codes = [s["responseCode"] for s in evidence["result"]["samples"] if s["label"].startswith("verify:")]
                require(evidence["result"]["verdict"] == "INCONCLUSIVE" and codes == ["VERIFY_ERROR"], "Infrastructure counted as business outcome")
                controls.append(task["kind"])
    require(sorted(controls) == ["REDIS", "SQL"], "Both infrastructure controls must execute")
    require(report.get("modelServerStopped") and all(c["removed"] for c in report["cleanup"]), "Temporary infrastructure was not cleaned up")
    return report, calls, {"modelCalls": len(calls), "nativeExecutions": executions, "evidenceFilesVerified": len(report["evidenceSha256"]), "infrastructureControls": controls}


def compare(before_dir, after_dir):
    before, before_calls, before_audit = inspect_round(before_dir)
    after, after_calls, after_audit = inspect_round(after_dir)
    for key in ("version", "origin", "scope", "attemptsPerTask", "configuredModel", "corpusSha256"):
        require(before[key] == after[key], "Comparison setting changed: " + key)
    require(sorted(before["images"].values()) == sorted(after["images"].values()), "Fixture images changed")
    changed = sorted(path for path in before["sourceSha256"].keys() | after["sourceSha256"].keys() if before["sourceSha256"].get(path) != after["sourceSha256"].get(path))
    require(set(changed) <= ALLOWED_CHANGES, "Evaluator or runtime changed outside generation fix: " + str(set(changed) - ALLOWED_CHANGES))
    for old, new in zip(before_calls, after_calls):
        require(json.loads(old["user"]) == json.loads(new["user"]), "Model task input changed")
        for key in ("configuredModel", "provider", "temperature", "maxTokens"):
            require(old[key] == new[key], "Model generation setting changed: " + key)
    summaries = {}
    for kind in ("SQL", "REDIS", "overall"):
        old = before["overall"] if kind == "overall" else before["byKind"][kind]
        new = after["overall"] if kind == "overall" else after["byKind"][kind]
        require((old["tasks"], old["validFaults"]) == (new["tasks"], new["validFaults"]), "Metric denominator changed")
        summaries[kind] = {"before": old, "after": new,
                           "generationAccuracyDeltaPercentagePoints": 100 * (new["generationCorrect"] - old["generationCorrect"]) / old["tasks"],
                           "detectionRateDeltaPercentagePoints": 100 * (new["detected"] - old["detected"]) / old["validFaults"]}
    old_trials = {t["id"]: t for t in before["trials"]}
    new_trials = {t["id"]: t for t in after["trials"]}
    require(old_trials.keys() == new_trials.keys(), "Task set changed")
    return {"status": "COMPARABLE", "before": str(before_dir), "after": str(after_dir), "model": after["configuredModel"], "metrics": summaries,
            "changedSourceFiles": changed, "audits": {"before": before_audit, "after": after_audit},
            "changedTasks": [{"id": key, "before": old_trials[key], "after": new_trials[key]} for key in old_trials if old_trials[key] != new_trials[key]],
            "abstention": {"before": before["abstention"], "after": after["abstention"]}, "usage": {"before": before["usage"], "after": after["usage"]}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", type=Path, required=True)
    parser.add_argument("--after", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    result = compare(args.before.resolve(), args.after.resolve())
    args.out.mkdir(parents=True, exist_ok=False)
    (args.out / "comparison.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    def ratio(metric, numerator, denominator):
        return f"{metric[numerator]}/{metric[denominator]}（{100 * metric[numerator] / metric[denominator]:.1f}%）"
    lines = ["# COUNT 数值类型修复：真实 LLM 前后对比", "", f"配置模型：{result['model']['name']}。同一任务、评分器、数据夹具和执行实现；每任务生成一次，不修正或重试候选。", "",
             "| 范围 | 修复前生成准确率 | 修复后生成准确率 | 修复前缺陷检出率 | 修复后缺陷检出率 |", "| --- | --- | --- | --- | --- |"]
    for kind in ("SQL", "REDIS", "overall"):
        m = result["metrics"][kind]
        label = {"SQL": "SQL", "REDIS": "Redis", "overall": "合计"}[kind]
        lines.append(f"| {label} | {ratio(m['before'], 'generationCorrect', 'tasks')} | {ratio(m['after'], 'generationCorrect', 'tasks')} | {ratio(m['before'], 'detected', 'validFaults')} | {ratio(m['after'], 'detected', 'validFaults')} |")
    m = result["metrics"]["overall"]
    lines += ["", f"生成准确率变化：{m['generationAccuracyDeltaPercentagePoints']:+.1f} 个百分点；固定分母缺陷检出率变化：{m['detectionRateDeltaPercentagePoints']:+.1f} 个百分点。", "",
              "## 任务变化", ""]
    for task in result["changedTasks"]:
        old_faults = {f["variant"]: f["status"] for f in task["before"]["faults"]}
        deltas = "；".join(f"{f['variant']}：{old_faults[f['variant']]} → {f['status']}" for f in task["after"]["faults"])
        lines.append(f"- {task['id']}：{task['before']['generationStatus']} → {task['after']['generationStatus']}；{deltas}。")
    lines += ["", "## 比较有效性", "", "对比程序逐项核验任务与缺陷分母、模型配置、温度与输出预算、模型公开输入、评分器/执行代码、夹具镜像及原始证据 SHA256。生成计划与原始模型响应一致，各缺陷执行的候选 hash 保持冻结，SQL/Redis 连接故障均单独为 INCONCLUSIVE。", "",
              "本次代码改变为生成提示、类型化 Schema 与结构化输出接线，以及对应测试和输出格式证据记录。运行中的业务服务没有替换。json_object 模式向提供方请求 JSON 格式，类型 Schema 作为生成指令；配置 json_schema 时另发送原生 Schema。实际请求模式见模型调用证据。原生后端继续执行严格数值校验，不把字符串自动转换成数字。", "",
              "这是两个单轮、单业务家族的小型合成样本。指标变化是本次观测，不能作为稳定提升或生产泛化结论；已执行场景的检出率与包含未执行场景的固定分母检出率应分开理解。", ""]
    (args.out / "comparison.md").write_text("\n".join(lines))
    print(args.out / "comparison.md")


if __name__ == "__main__":
    main()
