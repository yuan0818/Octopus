"""Evaluator-private calibration suites. These are never model-performance evidence."""
from copy import deepcopy

CONTEXT = {"analysisTaskId": 7, "projectId": 8, "commitId": "target", "branch": "main"}


def literal(value):
    return {"source": "literal", "value": value}


def context(key):
    return {"source": "context", "value": key}


def eq(path, value):
    return {"kind": "JSON_EQUALS", "path": path, "expected": value}


def same(path, key):
    return {"kind": "JSON_EQUALS_CONTEXT", "path": path, "expected": {"key": key}}


def step(id, method, path, status, checks=(), inputs=None, outputs=()):
    assertions = [{"kind": "STATUS_EQUALS", "expected": status}, *deepcopy(checks)]
    return {"id": id, "method": method, "path": path, "inputs": inputs or {},
            "outputs": list(outputs), "assertions": [{"id": f"check{i}", **a} for i, a in enumerate(assertions)]}


def strong_suite():
    auth = {"header.Authorization": literal("Bearer alice")}
    item = {**auth, "path.id": context("createdItem")}
    order = {"body.quantity": literal(2), "header.Idempotency-Key": literal("frozen-key")}
    order_path = {"path.id": context("orderId")}
    scope = {"type": "object", "required": ["data"], "properties": {"data": {
        "type": "array", "minItems": 1, "items": {"type": "object", "required": ["projectId", "commitId"],
        "properties": {"projectId": {"const": 8}, "commitId": {"const": "target"}}}}}}
    cases = [
        {"id": "task-details", "steps": [
            step("present", "GET", "/api/analysis/tasks/{id}", 200, [eq("$.success", True), same("$.data.id", "analysisTaskId")], {"path.id": context("analysisTaskId")}),
            step("missing", "GET", "/api/analysis/tasks/-1", 404, [eq("$.success", False), eq("$.code", 404), eq("$.data", None)])]},
        {"id": "endpoint-scope", "steps": [step("scope", "GET", "/api/query/endpoints", 200,
            [eq("$.success", True), {"kind": "SCHEMA_CONFORMS", "expected": scope}],
            {"query.projectId": context("projectId"), "query.commitId": context("commitId")})]},
        {"id": "item-lifecycle", "steps": [
            step("create", "POST", "/api/items", 201, [eq("$.success", True), eq("$.data.quantity", 2)], {**auth, "body.quantity": literal(2)}, [{"key": "createdItem", "path": "$.data.id"}]),
            step("read", "GET", "/api/items/{id}", 200, [eq("$.data.quantity", 2)], item),
            step("update", "PUT", "/api/items/{id}", 200, [eq("$.data.quantity", 5)], {**item, "body.quantity": literal(5)}),
            step("read-updated", "GET", "/api/items/{id}", 200, [eq("$.data.quantity", 5)], item),
            step("delete", "DELETE", "/api/items/{id}", 200, [eq("$.success", True)], item),
            step("read-deleted", "GET", "/api/items/{id}", 404, [eq("$.success", False), eq("$.data", None)], item)]},
        {"id": "quantity-boundary", "steps": [step("zero", "POST", "/api/items", 400,
            [eq("$.success", False), eq("$.data", None)], {**auth, "body.quantity": literal(0)})]},
        {"id": "authentication", "steps": [step("unauthenticated", "GET", "/api/items/1", 401, [eq("$.success", False)])]},
        {"id": "ownership", "steps": [step("other-owner", "GET", "/api/items/1", 403,
            [eq("$.success", False)], {"header.Authorization": literal("Bearer bob")})]},
        {"id": "pagination", "steps": [
            step("first-page", "GET", "/api/pages", 200, [eq("$.data[*].id", [1, 2])], outputs=[{"key": "cursor", "path": "$.nextCursor"}]),
            step("second-page", "GET", "/api/pages", 200, [eq("$.data[*].id", [3, 4]), eq("$.nextCursor", None)], {"query.cursor": context("cursor")})]},
        {"id": "order-idempotency", "steps": [
            step("create", "POST", "/api/orders", 201, [eq("$.data.state", "CREATED")], order, [{"key": "orderId", "path": "$.data.id"}]),
            step("retry", "POST", "/api/orders", 201, [same("$.data.id", "orderId")], order),
            step("stock", "GET", "/api/stock", 200, [eq("$.stock", 8), eq("$.charges", 200)])]},
        {"id": "order-cancellation", "steps": [
            step("create", "POST", "/api/orders", 201, [eq("$.data.state", "CREATED")], order, [{"key": "orderId", "path": "$.data.id"}]),
            step("cancel", "POST", "/api/orders/{id}/cancel", 200, [eq("$.data.state", "CANCELLED")], order_path),
            step("cancel-again", "POST", "/api/orders/{id}/cancel", 409, [eq("$.success", False)], order_path),
            step("stock", "GET", "/api/stock", 200, [eq("$.stock", 10), eq("$.charges", 200)])]},
        {"id": "discount", "steps": [step("quote", "POST", "/api/quote", 200, [eq("$.success", True), eq("$.total", 90),
            {"kind": "SCHEMA_CONFORMS", "expected": {"type": "object", "required": ["total"], "properties": {"total": {"type": "integer"}}}}], {"body.coupon": literal("SAVE10")})]},
        {"id": "coupon-rejection", "steps": [step("quote", "POST", "/api/quote", 200,
            [eq("$.success", False), eq("$.code", "INVALID_COUPON"), eq("$.total", None)], {"body.coupon": literal("INVALID")})]},
        {"id": "async-job", "steps": [
            step("submit", "POST", "/api/jobs", 202, [eq("$.state", "QUEUED")], outputs=[{"key": "jobId", "path": "$.id"}]),
            step("progress", "GET", "/api/jobs/{id}", 200, [eq("$.state", "RUNNING"), eq("$.result", None)], {"path.id": context("jobId")}),
            step("complete", "GET", "/api/jobs/{id}", 200, [eq("$.state", "SUCCEEDED"), eq("$.result.id", "result-1")], {"path.id": context("jobId")})]},
    ]
    return {"formatVersion": 2, "id": "human-strong", "origin": "HUMAN_AUTHORED_CALIBRATION", "cases": cases}


def weak_suite():
    suite = strong_suite()
    suite["id"] = "human-status-only"
    for case in suite["cases"]:
        for call in case["steps"]:
            call["assertions"] = [a for a in call["assertions"] if a["kind"] == "STATUS_EQUALS"]
    return suite
