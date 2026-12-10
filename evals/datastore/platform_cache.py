"""Test-only Redis cache for the running Octopus platform's datastore validation environment."""
import http.server
import json
import os
import socket
import urllib.request
import datetime

PREFIX = "octopus:analysis-task:self-validation:"
KEY = PREFIX + "5"
fault = "REFERENCE"
backend_calls = 0
FULL_FAULTS = {prefix + suffix for prefix in ("API_", "CACHE_", "BOTH_") for suffix in
               ("NULL_VALUE", "OPTIONAL_VALUE", "MISSING_FIELD", "EXTRA_FIELD", "TIME", "MISSING_STEP", "DUPLICATE_STEP", "EXTRA_STEP", "STEP_FIELD", "ID", "MESSAGE", "REORDER")}


def mutate(body, name):
    data = body["data"]
    if name == "NULL_VALUE": data["errorMessage"] = "__unexpected_non_null__"
    elif name == "OPTIONAL_VALUE": data["repoConfigId"] = 123456789
    elif name == "MISSING_FIELD": data.pop("repoConfigId", None)
    elif name == "EXTRA_FIELD": data["unexpectedField"] = True
    elif name == "TIME": data["createdAt"] = (datetime.datetime.fromisoformat(data["createdAt"]) + datetime.timedelta(microseconds=1)).isoformat()
    elif name == "MISSING_STEP": data["steps"].pop()
    elif name == "DUPLICATE_STEP": data["steps"].append(dict(data["steps"][0]))
    elif name == "EXTRA_STEP": data["steps"].append(dict(data["steps"][0], id=99999999))
    elif name == "STEP_FIELD": data["steps"][0]["stepName"] = "__incorrect_nested_value__"
    elif name == "ID": data["id"] += 1000000
    elif name == "MESSAGE": body["message"] = "__incorrect_envelope__"
    elif name == "REORDER": data["steps"].reverse()


def redis(*parts):
    with socket.create_connection((os.environ["REDIS_HOST"], 6379), timeout=5) as connection:
        chunks = [str(p).encode() for p in parts]
        connection.sendall(b"*" + str(len(chunks)).encode() + b"\r\n" + b"".join(b"$" + str(len(p)).encode() + b"\r\n" + p + b"\r\n" for p in chunks))
        stream = connection.makefile("rb"); line = stream.readline()
        if line[:1] == b"+": return line[1:-2].decode()
        if line[:1] == b":": return int(line[1:-2])
        if line[:1] == b"$":
            length = int(line[1:-2])
            return None if length < 0 else stream.read(length + 2)[:-2].decode()
        raise RuntimeError("Test Redis command failed")


class Handler(http.server.BaseHTTPRequestHandler):
    def respond(self, status, body):
        raw = json.dumps(body).encode(); self.send_response(status); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw))); self.end_headers(); self.wfile.write(raw)

    def do_GET(self):
        global backend_calls
        if self.path == "/__evaluation/state":
            value = redis("GET", KEY)
            self.respond(200, {"testOnly": True, "fault": fault, "backendCalls": backend_calls, "ttl": redis("TTL", KEY), "payload": None if value is None else json.loads(value)}); return
        if self.path != "/api/analysis/tasks/5": self.respond(404, {"message": "Only the selected read-only test API is available"}); return
        cached = redis("GET", KEY)
        if cached is None:
            with urllib.request.urlopen(os.environ["UPSTREAM_URL"] + self.path, timeout=15) as response: body = json.load(response)
            backend_calls += 1
            stored = json.loads(json.dumps(body))
            if fault == "STALE_STATUS": stored["data"]["status"] = "PENDING"
            if fault in {"CACHE_BRANCH", "BOTH_BRANCH"}: stored["data"]["branch"] = "__incorrect_branch__"
            if fault == "CACHE_CURRENT_STEP": stored["data"]["currentStep"] = "__incorrect_step__"
            if fault in FULL_FAULTS and fault.startswith(("CACHE_", "BOTH_")): mutate(stored, fault.split("_", 1)[1])
            if fault == "NO_EXPIRY": redis("SET", KEY, json.dumps(stored))
            elif fault != "MISSING": redis("SETEX", KEY, 120, json.dumps(stored))
        else: body = json.loads(cached)
        if fault in {"API_BRANCH", "BOTH_BRANCH"}: body["data"]["branch"] = "__incorrect_branch__"
        if fault == "API_CURRENT_STEP": body["data"]["currentStep"] = "__incorrect_step__"
        if fault in FULL_FAULTS and fault.startswith(("API_", "BOTH_")): mutate(body, fault.split("_", 1)[1])
        self.respond(200, body)

    def do_POST(self):
        global fault
        if self.path != "/__evaluation/control": self.respond(404, {}); return
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 < length <= 1024: self.respond(400, {}); return
        try: requested = json.loads(self.rfile.read(length))["fault"]
        except (ValueError, KeyError): self.respond(400, {}); return
        if requested not in FULL_FAULTS | {"REFERENCE", "STALE_STATUS", "MISSING", "NO_EXPIRY", "API_BRANCH", "API_CURRENT_STEP", "CACHE_BRANCH", "CACHE_CURRENT_STEP", "BOTH_BRANCH"}: self.respond(400, {}); return
        redis("DEL", KEY); fault = requested; self.respond(200, {"testOnly": True, "fault": fault})


if __name__ == "__main__":
    http.server.HTTPServer(("0.0.0.0", 8088), Handler).serve_forever()
