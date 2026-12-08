"""Task-level reliability, paired comparisons and evaluator-owned usage telemetry."""
from __future__ import annotations

from collections import defaultdict
import math
import random
import statistics


def wilson(successes, count, z=1.959963984540054):
    if not count:
        return None
    p = successes / count
    center = (p + z * z / (2 * count)) / (1 + z * z / count)
    radius = z * math.sqrt(p * (1 - p) / count + z * z / (4 * count * count)) / (1 + z * z / count)
    return [max(0, center - radius), min(1, center + radius)]


def quantile(values, p):
    return sorted(values)[max(0, math.ceil(len(values) * p) - 1)] if values else None


def reliability(results, ks=(1, 3, 5), bootstrap_samples=1000):
    grouped = defaultdict(list)
    for result in results:
        grouped[result.get("taskId", result["id"])].append(result["status"] == "PASS")
    tasks = {key: {"trials": len(values), "successes": sum(values), "successRate": sum(values) / len(values),
                   "wilson95": wilson(sum(values), len(values)), "flaky": 0 < sum(values) < len(values)} for key, values in grouped.items()}
    estimates = {}
    for k in ks:
        eligible = [t for t in tasks.values() if t["trials"] >= k]
        at_k, all_k = [], []
        for task in eligible:
            n, s = task["trials"], task["successes"]
            at_k.append(1 - (math.comb(n - s, k) / math.comb(n, k) if n - s >= k else 0))
            all_k.append(math.comb(s, k) / math.comb(n, k) if s >= k else 0)
        estimates[str(k)] = {"eligibleTasks": len(eligible), "totalTasks": len(tasks),
                             "passAtK": statistics.mean(at_k) if at_k else None, "passAllK": statistics.mean(all_k) if all_k else None}
    rates = [t["successRate"] for t in tasks.values()]
    interval = None
    if len(rates) >= 2:
        rng = random.Random(20261207)
        samples = [statistics.mean(rng.choices(rates, k=len(rates))) for _ in range(bootstrap_samples)]
        interval = [quantile(samples, .025), quantile(samples, .975)]
    family_tasks = defaultdict(set)
    for result in results:
        if result.get("family"):
            family_tasks[result["family"]].add(result.get("taskId", result["id"]))
    family_rates = [statistics.mean(tasks[key]["successRate"] for key in ids) for ids in family_tasks.values()]
    family_interval = None
    if len(family_rates) >= 2:
        rng = random.Random(20261207)
        draws = [statistics.mean(rng.choices(family_rates, k=len(family_rates))) for _ in range(bootstrap_samples)]
        family_interval = [quantile(draws, .025), quantile(draws, .975)]
    return {"uniqueTasks": len(tasks), "attempts": len(results), "taskMacroSuccessRate": statistics.mean(rates) if rates else None,
            "taskClusterBootstrap95": interval, "flakyTaskRate": sum(t["flaky"] for t in tasks.values()) / len(tasks) if tasks else None,
            "families": len(family_rates), "familyMacroSuccessRate": statistics.mean(family_rates) if family_rates else None,
            "familyClusterBootstrap95": family_interval,
            "byTask": tasks, "repeatedSuccess": estimates,
            "boundary": "task-cluster bootstrap; few task families give weak generalization evidence; pass@k is not pass^k"}


def telemetry(events, trial_id):
    """Only events supplied by the evaluator, never metrics echoed by the Agent."""
    selected, ids = [], {}
    for event in events:
        if event.get("trialId") != trial_id:
            continue
        id = event.get("eventId")
        if not id:
            raise ValueError("telemetry eventId is required")
        if id in ids:
            if event != ids[id]:
                raise ValueError("conflicting duplicate telemetry event")
            continue
        ids[id] = event
        selected.append(event)
    model = [e for e in selected if e.get("kind") == "MODEL_CALL"]
    ends = [e for e in selected if e.get("kind") == "TRIAL_END"]
    complete = len(ends) == 1 and ends[0].get("modelCalls") == len(model) and ends[0].get("coverageComplete") is True
    def number(value):
        return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0
    for event in selected:
        for key in ("inputTokens", "outputTokens", "providerCostUsd", "latencySeconds", "seconds"):
            if key in event and not number(event[key]):
                raise ValueError("invalid nonnegative telemetry value: " + key)
    usage_complete = complete and all(all(number(e.get(k)) for k in ("inputTokens", "outputTokens")) for e in model)
    cost_complete = complete and all(number(e.get("providerCostUsd")) for e in model)
    edits = [e for e in selected if e.get("kind") == "INTERVENTION" and e.get("category") == "EDIT"]
    interventions = [e for e in selected if e.get("kind") == "INTERVENTION"]
    tools = [e for e in selected if e.get("kind") == "TOOL_CALL"]
    decisions = [e for e in selected if e.get("kind") == "ADJUDICATION"]
    return {"telemetryComplete": complete, "modelCalls": len(model) if complete else None,
            "inputTokens": sum(e["inputTokens"] for e in model) if usage_complete else None,
            "outputTokens": sum(e["outputTokens"] for e in model) if usage_complete else None,
            "providerCostUsd": sum(e["providerCostUsd"] for e in model) if cost_complete else None,
            "observedModelCalls": len(model), "toolCalls": len(tools) if complete else None,
            "toolFailureRate": sum(e.get("outcome") != "SUCCESS" for e in tools) / len(tools) if complete and tools else None,
            "humanEditCount": len(edits) if complete else None,
            "humanSeconds": sum(e["seconds"] for e in interventions) if complete and all("seconds" in e for e in interventions) else None,
            "constraintViolations": sum(e.get("kind") == "CONSTRAINT_VIOLATION" for e in selected) if complete or any(e.get("kind") == "CONSTRAINT_VIOLATION" for e in selected) else None,
            "adjudication": decisions[-1] if len(decisions) == 1 else None}


def quality_metrics(results):
    """Report missing denominators explicitly, with no fabricated aggregate cost."""
    measured = [r.get("metrics", {}) for r in results]
    cost_complete = bool(results) and all(m.get("providerCostUsd") is not None for m in measured)
    successes = sum(r["status"] == "PASS" for r in results)
    decisions = [m["adjudication"] for m in measured if m.get("adjudication")]
    completed_claims = [d for d in decisions if d.get("declaredComplete") is True and isinstance(d.get("goalVerified"), bool)]
    diagnosed = [d for d in decisions if isinstance(d.get("rootCauseCorrect"), bool)]
    known_interventions = [(r, m) for r, m in zip(results, measured) if m.get("humanEditCount") is not None]
    generation = [m["generationSeconds"] for m in measured if m.get("generationSeconds") is not None]
    evaluation = [m["evaluationSeconds"] for m in measured if m.get("evaluationSeconds") is not None]
    return {"generationMeasuredTrials": len(generation), "p50GenerationSeconds": quantile(generation, .5), "p95GenerationSeconds": quantile(generation, .95),
            "p50EvaluationSeconds": quantile(evaluation, .5), "p95EvaluationSeconds": quantile(evaluation, .95),
            "costMeasuredTrials": sum(m.get("providerCostUsd") is not None for m in measured),
            "totalProviderCostUsd": sum(m["providerCostUsd"] for m in measured) if cost_complete else None,
            "costPerSuccessfulTaskUsd": sum(m["providerCostUsd"] for m in measured) / successes if cost_complete and successes else None,
            "unassistedSuccessRate": sum(r["status"] == "PASS" and m["humanEditCount"] == 0 for r, m in known_interventions) / len(known_interventions) if known_interventions else None,
            "interventionMeasuredTrials": len(known_interventions),
            "falseCompletionRate": sum(d.get("goalVerified") is not True for d in completed_claims) / len(completed_claims) if completed_claims else None,
            "completionAdjudicatedClaims": len(completed_claims),
            "rootCauseAccuracy": sum(d["rootCauseCorrect"] for d in diagnosed) / len(diagnosed) if diagnosed else None,
            "diagnosisAdjudicatedTrials": len(diagnosed)}


def paired_delta(before, after, samples=1000):
    old, new = defaultdict(list), defaultdict(list)
    for r in before:
        old[r.get("taskId", r["id"])].append(r["status"] == "PASS")
    for r in after:
        new[r.get("taskId", r["id"])].append(r["status"] == "PASS")
    if set(old) != set(new):
        raise ValueError("paired comparison needs the same task identities")
    deltas = [statistics.mean(new[key]) - statistics.mean(old[key]) for key in old]
    interval = None
    if len(deltas) >= 2:
        rng = random.Random(20261207)
        draws = [statistics.mean(rng.choices(deltas, k=len(deltas))) for _ in range(samples)]
        interval = [quantile(draws, .025), quantile(draws, .975)]
    return {"taskMacroSuccessDelta": statistics.mean(deltas) if deltas else None, "pairedTaskBootstrap95": interval, "uniqueTasks": len(deltas)}
