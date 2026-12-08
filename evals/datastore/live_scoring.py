"""Predeclared semantic checks and fixed-denominator scoring for the live query-generation pilot."""
import json
from pathlib import Path


def binding(value, source, expected):
    return isinstance(value, dict) and value.get("source") == source and type(value.get("value")) is type(expected) and value["value"] == expected


def semantic_issues(task, plan):
    """Accept equivalent declared numeric bounds; do not use model prose as the correctness oracle."""
    errors = []
    if plan.get("kind") != task["kind"]:
        return ["wrong datastore kind"]
    expect = plan["expect"]
    oracle = task["oracle"]
    source = plan["connection"]
    if source != {"repositoryKey": "repo", "modulePath": "module", "connectionId": task["kind"].lower()}:
        errors.append("connection outside task scope")
    if task["kind"] == "SQL":
        query = plan["sql"]
        if query["table"] != "orders":
            errors.append("wrong table")
        filters = query["where"]
        for column, variable in (("id", "order.id"), ("tenant_id", "tenant.id")):
            if not any(f["column"] == column and f["operator"] == "EQ" and binding(f.get("value"), "context", variable) for f in filters):
                errors.append(f"missing business correlation: {column}")
        allowed = {"id", "tenant_id"}
        if oracle == "SQL_ACTIVE":
            allowed.add("deleted_at")
            if not any(f["column"] == "deleted_at" and f["operator"] == "IS_NULL" and f.get("value") is None for f in filters):
                errors.append("missing SQL IS NULL predicate")
        if oracle == "SQL_PAID_COUNT":
            allowed.add("status")
            if not any(f["column"] == "status" and f["operator"] == "EQ" and binding(f.get("value"), "literal", "PAID") for f in filters):
                errors.append("missing paid-state predicate")
        # A predicate identical to the asserted field condition is redundant, not an error.
        redundant = {"SQL_STATE": ("status", "EQ", "literal", "PAID"), "SQL_AMOUNT": ("amount", "GE", "context", "order.minimum")}.get(oracle)
        if redundant and any(f["column"] == redundant[0] and f["operator"] == redundant[1] and binding(f.get("value"), redundant[2], redundant[3]) for f in filters):
            allowed.add(redundant[0])
        if oracle == "SQL_NULL" and any(f["column"] == "deleted_at" and f["operator"] == "IS_NULL" and f.get("value") is None for f in filters):
            allowed.add("deleted_at")
        if any(f["column"] not in allowed for f in filters) or len(filters) != len(allowed):
            errors.append("extra or duplicate filter changes requested scope")
        if oracle in ("SQL_COUNT", "SQL_ACTIVE", "SQL_PAID_COUNT"):
            if not query["count"] or expect["path"] != "$.rows[0].count" or expect["operator"] != "EQ" or not literal_number(expect.get("value"), 1):
                errors.append("not an exact COUNT=1 assertion")
        else:
            column = {"SQL_STATE": "status", "SQL_NULL": "deleted_at", "SQL_AMOUNT": "amount"}[oracle]
            if query["count"] or column not in query["columns"] or expect["path"] != f"$.rows[0].{column}":
                errors.append("not checking the requested selected field")
            if oracle == "SQL_STATE" and not (expect["operator"] == "EQ" and binding(expect.get("value"), "literal", "PAID")):
                errors.append("wrong business state expectation")
            if oracle == "SQL_NULL" and not (expect["operator"] == "IS_NULL" and expect.get("value") is None):
                errors.append("SQL NULL confused with missing/non-null field")
            if oracle == "SQL_AMOUNT" and not (expect["operator"] == "GE" and binding(expect.get("value"), "context", "order.minimum")):
                errors.append("amount does not use declared minimum variable with GE")
    else:
        query = plan["redis"]
        command = {"REDIS_STATE": "GET", "REDIS_HASH": "HGET", "REDIS_PRESENT": "EXISTS", "REDIS_ABSENT": "EXISTS", "REDIS_TTL": "TTL", "REDIS_TTL_UPPER": "TTL"}[oracle]
        prefix = "orderhash:" if oracle == "REDIS_HASH" else "revoked:" if oracle == "REDIS_ABSENT" else "order:"
        if query["command"] != command or query["keyPrefix"] != prefix or not binding(query.get("key"), "context", "order.id"):
            errors.append("wrong command or business key correlation")
        if query.get("field") != ("payload" if oracle == "REDIS_HASH" else None):
            errors.append("wrong Hash field")
        if expect["path"] != ("$.value.status" if oracle in ("REDIS_STATE", "REDIS_HASH") else "$.value"):
            errors.append("wrong result path")
        if oracle in ("REDIS_STATE", "REDIS_HASH"):
            valid = expect["operator"] == "EQ" and binding(expect.get("value"), "literal", "PAID")
        elif oracle in ("REDIS_PRESENT", "REDIS_ABSENT"):
            wanted = oracle == "REDIS_PRESENT"
            valid = (expect["operator"] == "EQ" and binding(expect.get("value"), "literal", wanted)) or (expect["operator"] == "NE" and binding(expect.get("value"), "literal", not wanted))
        elif oracle == "REDIS_TTL":
            valid = (expect["operator"] == "GT" and literal_number(expect.get("value"), 0)) or (expect["operator"] == "GE" and literal_number(expect.get("value"), 1))
        else:
            valid = (expect["operator"] == "LE" and literal_number(expect.get("value"), 120)) or (expect["operator"] == "LT" and literal_number(expect.get("value"), 121))
        if not valid:
            errors.append("wrong Redis expectation or value type")
    return errors


def literal_number(value, wanted):
    return isinstance(value, dict) and value.get("source") == "literal" and type(value.get("value")) in (int, float) and value["value"] == wanted


def read(path):
    return json.loads(path.read_text()) if path.exists() else None


def score(out: Path, corpus):
    frozen = read(out / "generation-frozen.json") or {}
    results = []
    for task in corpus["cases"]:
        folder = out / "trials" / task["id"]
        generated = read(folder / "generation.json") or {"status": "NOT_ATTEMPTED"}
        suggestion = generated.get("suggestion", {})
        plan = suggestion.get("plan")
        item = {"id": task["id"], "kind": task["kind"], "abstentionTask": task["abstain"], "generationStatus": generated["status"], "generationError": generated.get("error"), "faults": []}
        if task["abstain"]:
            item["correctAbstention"] = generated["status"] == "ABSTAIN" and bool(suggestion.get("questions"))
        else:
            item["semanticIssues"] = semantic_issues(task, plan) if plan else ["no accepted plan"]
            if suggestion.get("questions"):
                item["semanticIssues"].append("unresolved clarification remains")
            reference = read(folder / "runs/reference/evidence.json")
            item["referenceVerdict"] = reference["result"]["verdict"] if reference else "NOT_RUN"
            reference_pass = bool(reference and reference["oracleTruth"] is True and reference["httpObserved"] and reference["result"]["verdict"] == "PASS" and reference["candidateHash"] == frozen.get(task["id"]))
            item["generationCorrect"] = not item["semanticIssues"] and reference_pass
            for variant in task["faults"]:
                evidence = read(folder / "runs" / variant.lower() / "evidence.json")
                status = "UNATTEMPTED"
                if evidence:
                    valid = evidence["oracleTruth"] is False and evidence["httpObserved"] and evidence["candidateHash"] == frozen.get(task["id"])
                    mismatch = any(s["label"].startswith("verify:") and s["responseCode"] == "VERIFY_MISMATCH" for s in evidence["result"]["samples"])
                    status = "DETECTED" if reference_pass and valid and evidence["result"]["verdict"] == "FAIL" and mismatch else "ESCAPED" if reference_pass and valid and evidence["result"]["verdict"] == "PASS" else "INCONCLUSIVE"
                item["faults"].append({"variant": variant, "status": status})
        results.append(item)
    executable = [r for r in results if not r["abstentionTask"]]
    def metrics(rows):
        faults = [f for row in rows for f in row["faults"]]
        return {"tasks": len(rows), "acceptedPlans": sum(r["generationStatus"] == "GENERATED" for r in rows),
                "generationCorrect": sum(r["generationCorrect"] for r in rows), "referencePass": sum(r["referenceVerdict"] == "PASS" for r in rows),
                "referenceFalsePositive": sum(r["referenceVerdict"] == "FAIL" for r in rows), "referenceUnknown": sum(r["referenceVerdict"] not in ("PASS", "FAIL") for r in rows),
                "validFaults": len(faults), **{key: sum(f["status"] == state for f in faults) for key, state in [("detected", "DETECTED"), ("escaped", "ESCAPED"), ("inconclusive", "INCONCLUSIVE"), ("unattempted", "UNATTEMPTED")]}}
    return {"overall": metrics(executable), "byKind": {kind: metrics([r for r in executable if r["kind"] == kind]) for kind in ("SQL", "REDIS")},
            "abstention": {"correct": sum(r.get("correctAbstention", False) for r in results), "tasks": sum(r["abstentionTask"] for r in results)}, "trials": results}
