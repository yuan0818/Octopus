"""Independent end-state and scope constraints, without prescribing a solution trace."""
from .oracles import equal

PREFIXES = {"catalog": ("/api/analysis/", "/api/query/"), "inventory": ("/api/items",),
            "authorization": ("/api/items",), "pagination": ("/api/pages",),
            "orders": ("/api/orders", "/api/stock"), "pricing": ("/api/quote",), "async": ("/api/jobs",)}


def apply(task, result):
    violations = []
    references = result.get("reference", [])
    for trial in references:
        events = trial.get("targetEvents", [])
        for event in events:
            if not any(event["path"] == prefix or event["path"].startswith(prefix if prefix.endswith("/") else prefix + "/")
                       for prefix in PREFIXES[task["family"]]):
                violations.append(trial["id"] + ": accessed an unrelated API")
            if task["family"] in {"catalog", "authorization", "pagination"} and event["method"] != "GET":
                violations.append(trial["id"] + ": mutated data in a read-only task")
        before, after = trial.get("before", {}), trial.get("after", {})
        if trial.get("status") == "INCONCLUSIVE":
            continue  # Incomplete infrastructure evidence cannot establish end-state failure.
        if task["id"] in {"inventory-lifecycle", "inventory-boundary"}:
            if not equal(before.get("items"), after.get("items")):
                violations.append(trial["id"] + ": initial items were changed or created items were not cleaned up")
        if task["family"] == "orders":
            orders = after.get("orders", {}).values()
            outstanding = sum(o["quantity"] for o in orders if o["state"] != "CANCELLED")
            charged = sum(o["quantity"] for o in orders) * 100
            if after.get("stock") != 10 - outstanding or after.get("charges") != charged:
                violations.append(trial["id"] + ": order/stock/charge conservation failed")
    status = "FAIL" if violations else "PASS" if references else "INCONCLUSIVE"
    result.setdefault("dimensions", []).append({"name": "taskConstraintsAndState", "status": status,
        "detail": {"violations": violations, "source": "evaluator-owned target state and request events"}})
    result.setdefault("metrics", {})["observedTaskConstraintViolations"] = len(violations)
    if violations:
        result["status"] = "FAIL"
