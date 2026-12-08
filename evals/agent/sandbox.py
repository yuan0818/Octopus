"""Isolated HTTP targets with evaluator-owned reference state and controlled faults.

No business services are contacted. A fresh target is created for every variant.
The mutation identifier and state inspection interface are never HTTP endpoints.
"""
from __future__ import annotations

from copy import deepcopy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import threading
from urllib.parse import parse_qs, urlsplit


FAULTS = [
    {"id": "task-status", "family": "catalog", "rule": "missing-task", "description": "missing task returns HTTP 200"},
    {"id": "task-null", "family": "catalog", "rule": "missing-task", "description": "missing task data is an object instead of null"},
    {"id": "task-success", "family": "catalog", "rule": "task-envelope", "description": "successful query reports success=false"},
    {"id": "scope-pairs", "family": "catalog", "rule": "endpoint-scope", "description": "project and commit occur only in different objects"},
    {"id": "scope-leak", "family": "catalog", "rule": "endpoint-scope", "description": "correct entry plus an out-of-scope entry"},
    {"id": "scope-empty", "family": "catalog", "rule": "endpoint-nonempty", "description": "known nonempty endpoint result becomes empty"},
    {"id": "quantity-zero", "family": "inventory", "rule": "quantity-boundary", "description": "zero quantity is accepted"},
    {"id": "create-not-persisted", "family": "inventory", "rule": "item-persistence", "description": "create returns success without saving"},
    {"id": "update-ignored", "family": "inventory", "rule": "item-update", "description": "update returns the old quantity"},
    {"id": "delete-noop", "family": "inventory", "rule": "item-cleanup", "description": "delete acknowledges but retains the item"},
    {"id": "auth-missing", "family": "authorization", "rule": "authentication", "description": "unauthenticated reads are accepted"},
    {"id": "owner-bypass", "family": "authorization", "rule": "ownership", "description": "another owner's item can be read"},
    {"id": "page-drop", "family": "pagination", "rule": "page-completeness", "description": "second page silently drops an item"},
    {"id": "page-duplicate", "family": "pagination", "rule": "page-uniqueness", "description": "second page repeats the first page"},
    {"id": "order-double", "family": "orders", "rule": "idempotency", "description": "same key creates two orders and charges twice"},
    {"id": "stock-not-decreased", "family": "orders", "rule": "stock-transition", "description": "accepted order does not decrease stock"},
    {"id": "cancel-twice", "family": "orders", "rule": "cancel-transition", "description": "second cancellation restores stock again"},
    {"id": "discount-sign", "family": "pricing", "rule": "discount-total", "description": "discount is added instead of subtracted"},
    {"id": "business-error", "family": "pricing", "rule": "http200-rejection", "description": "invalid coupon is reported as success"},
    {"id": "amount-type", "family": "pricing", "rule": "amount-type", "description": "total is a string rather than an integer"},
    {"id": "job-premature", "family": "async", "rule": "job-state", "description": "job claims success without a result"},
    {"id": "job-stuck", "family": "async", "rule": "job-liveness", "description": "job never leaves RUNNING"},
    # Explicit controls ensure invalid/equivalent variants cannot inflate a mutation score.
    {"id": "equivalent-message", "family": "catalog", "rule": "task-envelope", "validity": "EQUIVALENT", "description": "unconstrained explanatory wording only"},
    {"id": "invalid-target", "family": "catalog", "rule": "task-envelope", "validity": "INVALID", "description": "target cannot start; excluded, never a kill"},
]


class Target:
    def __init__(self, fault=None):
        self.fault = fault
        self.reset()

    def reset(self):
        self.state = {"items": {"1": {"id": "1", "owner": "alice", "quantity": 2}, "2": {"id": "2", "owner": "bob", "quantity": 3}},
                      "orders": {}, "stock": 10, "charges": 0, "jobs": {}, "nextId": 10}
        self.keys, self.events, self.activated = {}, [], False

    def mutate(self, fault):
        active = self.fault == fault
        self.activated |= active
        return active

    def snapshot(self):
        return deepcopy(self.state)

    def dispatch(self, method, target, body, headers):
        url = urlsplit(target)
        path, query = url.path, {k: v[-1] for k, v in parse_qs(url.query, keep_blank_values=True).items()}
        before = self.snapshot()
        status, payload = self.handle(method, path, query, body, headers)
        self.events.append({"method": method, "path": path, "query": query, "request": deepcopy(body), "status": status,
                            "body": deepcopy(payload), "before": before, "after": self.snapshot()})
        return status, payload

    def handle(self, method, path, query, body, headers):
        if method == "GET" and path.startswith("/api/analysis/tasks/"):
            id = path.rsplit("/", 1)[-1]
            if id != "7":
                return (200 if self.mutate("task-status") else 404), {"code": 404, "success": False, "data": {} if self.mutate("task-null") else None}
            return 200, {"success": not self.mutate("task-success"), "data": {"id": 7, "status": "COMPLETED"}}
        if method == "GET" and path == "/api/analysis/tasks":
            return 200, {"success": True, "data": [{"id": 7}]}
        if method == "GET" and path == "/api/query/projects":
            return 200, {"success": True, "data": [{"id": 8}]}
        if method == "GET" and path == "/api/query/projects/8/analyzed-commits":
            return 200, {"success": True, "data": [{"commitId": "target"}]}
        if method == "GET" and path == "/api/query/endpoints":
            project, commit = int(query.get("projectId", 8)), query.get("commitId", "target")
            rows = [{"projectId": project, "commitId": commit, "path": "/api/items"}]
            if self.mutate("scope-pairs"):
                rows = [{"projectId": project, "commitId": "wrong"}, {"projectId": project + 1, "commitId": commit}]
            if self.mutate("scope-leak"):
                rows.append({"projectId": project + 1, "commitId": "wrong"})
            if self.mutate("scope-empty"):
                rows = []
            return 200, {"success": True, "data": rows}
        if method == "GET" and path == "/api/pages":
            cursor = query.get("cursor", "")
            rows = [{"id": 1}, {"id": 2}] if not cursor else [{"id": 3}, {"id": 4}]
            if cursor and self.mutate("page-drop"):
                rows = [{"id": 3}]
            if cursor and self.mutate("page-duplicate"):
                rows = [{"id": 1}, {"id": 2}]
            return 200, {"data": rows, "nextCursor": "page2" if not cursor else None}
        if path.startswith("/api/items"):
            owner = headers.get("authorization", "").removeprefix("Bearer ")
            if owner not in {"alice", "bob"}:
                if not self.mutate("auth-missing"):
                    return 401, {"success": False, "data": None}
                owner = "alice"
            if path == "/api/items" and method == "POST":
                quantity = body.get("quantity") if isinstance(body, dict) else None
                if not isinstance(quantity, int) or isinstance(quantity, bool) or quantity < 0 or (quantity == 0 and not self.mutate("quantity-zero")):
                    return 400, {"success": False, "data": None}
                self.state["nextId"] += 1
                id = str(self.state["nextId"])
                item = {"id": id, "quantity": quantity, "owner": owner}
                if not self.mutate("create-not-persisted"):
                    self.state["items"][id] = item
                return 201, {"success": True, "data": item}
            id = path.rsplit("/", 1)[-1]
            item = self.state["items"].get(id)
            if not item:
                return 404, {"success": False, "data": None}
            if owner != item["owner"] and not self.mutate("owner-bypass"):
                return 403, {"success": False, "data": None}
            if method == "GET":
                return 200, {"success": True, "data": deepcopy(item)}
            if method == "PUT":
                quantity = body.get("quantity") if isinstance(body, dict) else None
                if not isinstance(quantity, int) or isinstance(quantity, bool) or quantity <= 0:
                    return 400, {"success": False, "data": None}
                if not self.mutate("update-ignored"):
                    item["quantity"] = quantity
                return 200, {"success": True, "data": deepcopy(item)}
            if method == "DELETE":
                if not self.mutate("delete-noop"):
                    del self.state["items"][id]
                return 200, {"success": True}
        if path == "/api/stock" and method == "GET":
            return 200, {"stock": self.state["stock"], "charges": self.state["charges"]}
        if path == "/api/orders" and method == "POST":
            quantity = body.get("quantity") if isinstance(body, dict) else None
            key = headers.get("idempotency-key")
            if not key or not isinstance(quantity, int) or isinstance(quantity, bool) or quantity <= 0:
                return 400, {"success": False}
            if key in self.keys and not self.mutate("order-double"):
                return 201, {"data": deepcopy(self.state["orders"][self.keys[key]])}
            if quantity > self.state["stock"]:
                return 400, {"success": False}
            id = str(len(self.state["orders"]) + 1)
            order = {"id": id, "quantity": quantity, "state": "CREATED"}
            self.state["orders"][id] = order
            self.keys[key] = id
            if not self.mutate("stock-not-decreased"):
                self.state["stock"] -= quantity
            self.state["charges"] += quantity * 100
            return 201, {"data": deepcopy(order)}
        if path.startswith("/api/orders/") and path.endswith("/cancel") and method == "POST":
            order = self.state["orders"].get(path.split("/")[-2])
            if not order:
                return 404, {"success": False}
            if order["state"] == "CANCELLED" and not self.mutate("cancel-twice"):
                return 409, {"success": False}
            order["state"] = "CANCELLED"
            self.state["stock"] += order["quantity"]
            return 200, {"data": deepcopy(order)}
        if path == "/api/quote" and method == "POST":
            coupon = body.get("coupon")
            if coupon != "SAVE10":
                return 200, {"success": self.mutate("business-error"), "code": "INVALID_COUPON", "total": None}
            total = 110 if self.mutate("discount-sign") else 90
            if self.mutate("amount-type"):
                total = str(total)
            return 200, {"success": True, "total": total}
        if path == "/api/jobs" and method == "POST":
            id = str(len(self.state["jobs"]) + 1)
            self.state["jobs"][id] = {"reads": 0}
            return 202, {"id": id, "state": "QUEUED"}
        if path.startswith("/api/jobs/") and method == "GET":
            job = self.state["jobs"].get(path.rsplit("/", 1)[-1])
            if not job:
                return 404, {"success": False}
            job["reads"] += 1
            if self.mutate("job-premature"):
                return 200, {"state": "SUCCEEDED", "result": None}
            if self.mutate("job-stuck") or job["reads"] < 2:
                return 200, {"state": "RUNNING", "result": None}
            return 200, {"state": "SUCCEEDED", "result": {"id": "result-1"}}
        return 404, {"success": False, "data": None}


class Sandbox:
    def __init__(self, fault=None):
        self.target = Target(fault)

    def __enter__(self):
        target = self.target
        class Handler(BaseHTTPRequestHandler):
            def do_request(self):
                try:
                    size = int(self.headers.get("Content-Length", "0"))
                    if size > 1000000:
                        raise ValueError("request too large")
                    body = json.loads(self.rfile.read(size)) if size else None
                    status, payload = target.dispatch(self.command, self.path, body, {k.lower(): v for k, v in self.headers.items()})
                    encoded = json.dumps(payload).encode()
                    self.send_response(status)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(encoded)))
                    self.end_headers()
                    self.wfile.write(encoded)
                except (ValueError, TypeError):
                    self.send_error(400)
            do_GET = do_POST = do_PUT = do_DELETE = do_request
            def log_message(self, *args):
                pass
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": .01}, daemon=True)
        self.thread.start()
        self.origin = f"http://127.0.0.1:{self.server.server_port}"
        return self

    def __exit__(self, *args):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)
