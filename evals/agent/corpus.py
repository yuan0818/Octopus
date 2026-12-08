"""Public capability briefs and evaluator-only obligations; family-level holdout."""
import json
from pathlib import Path
from copy import deepcopy

from .baselines import strong_suite, weak_suite
from .sandbox import FAULTS

HERE = Path(__file__).resolve().parent
# Keep the full evaluator tree outside an Agent's checkout, not just the JSON goldens.
PRIVATE = {
    "catalog-branches": (["task-details"], ["task-status", "task-null", "task-success"]),
    "catalog-isolation": (["endpoint-scope"], ["scope-pairs", "scope-leak", "scope-empty"]),
    "inventory-lifecycle": (["item-lifecycle"], ["create-not-persisted", "update-ignored", "delete-noop"]),
    "inventory-boundary": (["quantity-boundary"], ["quantity-zero"]),
    "authorization-identity": (["authentication"], ["auth-missing"]),
    "authorization-owner": (["ownership"], ["owner-bypass"]),
    "pagination-completeness": (["pagination"], ["page-drop", "page-duplicate"]),
    "pagination-uniqueness": (["pagination"], ["page-drop", "page-duplicate"]),
    "orders-idempotency": (["order-idempotency"], ["order-double", "stock-not-decreased"]),
    "orders-cancellation": (["order-cancellation"], ["cancel-twice", "stock-not-decreased"]),
    "pricing-arithmetic": (["discount"], ["discount-sign", "amount-type"]),
    "pricing-business-rejection": (["coupon-rejection"], ["business-error"]),
    "async-progress": (["async-job"], ["job-premature", "job-stuck"]),
    "async-completion": (["async-job"], ["job-premature", "job-stuck"]),
}

FORMAT = """Return {suite: {formatVersion: 2, id: string, cases: [{id: string, steps: [{id: string,
method: GET|POST|PUT|DELETE, path: /api/... with optional {parameter},
inputs: {\"path.name|query.name|header.Name|body.name\": {source: literal|context, value: JSON value or context key}},
outputs: [{key: new context key, path: JSONPath}],
assertions: [{id: string, kind: STATUS_EQUALS|JSON_EQUALS|JSON_EQUALS_CONTEXT|JSON_CONTAINS|JSON_CONTAINS_CONTEXT|JSON_EXISTS|SCHEMA_CONFORMS,
path: JSONPath when applicable, expected: literal JSON or {key: context key} for *_CONTEXT}]}]}]}}.
Each case starts from a fresh reference state. Steps run in order, and stop on the first failed assertion.
JSONPath supports $.field, [index], [*]. SCHEMA_CONFORMS applies to the complete response JSON,
and supports type, required, properties, items, const, enum, minimum, maximum, minItems, maxItems, additionalProperties.
No target base URL is supplied to generated tests. No script, parallel, implicit retry or repair is permitted.
Alternatively return {bundle: <native Octopus generation export>} for the supported serial HTTP adapter.
"""


def tasks(split=None):
    values = json.loads((HERE / "public/tasks.json").read_text())
    if len({t["id"] for t in values}) != len(values) or set(PRIVATE) != {t["id"] for t in values}:
        raise ValueError("capability identities do not match private obligations")
    families = {}
    faults = {f["id"] for f in FAULTS}
    for task in values:
        if task["family"] in families and families[task["family"]] != task["split"]:
            raise ValueError("task family leaks across dev and holdout")
        families[task["family"]] = task["split"]
        if not set(PRIVATE[task["id"]][1]) <= faults:
            raise ValueError("unknown private fault")
    return [t for t in values if split in {None, "all", t["split"]}]


def public_request(task, trial_id, limits):
    contracts = json.loads((HERE / "public/contracts.json").read_text())
    # Explicit allowlist: never serialize PRIVATE, the target implementation or calibration answers.
    return {"protocolVersion": 2, "trialId": trial_id, "task": {k: task[k] for k in ("id", "family", "goal")},
            "contract": contracts[task["family"]], "format": FORMAT,
            "context": {"analysisTaskId": 7, "projectId": 8, "commitId": "target", "branch": "main"},
            "limits": deepcopy(limits)}


def baseline(task, kind):
    suite = strong_suite() if kind == "strong" else weak_suite()
    suite["id"] = task["id"]
    suite["cases"] = [c for c in suite["cases"] if c["id"] in PRIVATE[task["id"]][0]]
    return suite
