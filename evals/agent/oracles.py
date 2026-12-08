"""Independent value and HTTP oracles. Never use the agent's PASS flag as an oracle."""
from __future__ import annotations

import json
import re
from copy import deepcopy
from decimal import Decimal, localcontext
from hashlib import sha256


class Unverifiable(ValueError):
    """Evidence or a supported evaluator is absent; this is not a business failure."""


def native_json(value):
    """TestingJson's sorted JSON/BigDecimal encoding, for independently recomputing locks."""
    if isinstance(value, dict):
        return "{" + ",".join(native_json(k) + ":" + native_json(v) for k, v in sorted(value.items())) + "}"
    if isinstance(value, list):
        return "[" + ",".join(native_json(v) for v in value) + "]"
    if isinstance(value, (int, float, Decimal)) and not isinstance(value, bool):
        with localcontext() as context:
            context.prec = max(50, len(str(value)) + 10)
            number = Decimal(str(value)).normalize()
            if not number.is_finite():
                raise ValueError("nonfinite number")
            return str(number) if number else "0"
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")


def native_hash(value):
    return sha256(native_json(value).encode()).hexdigest()


def equal(left, right):
    return native_json(left) == native_json(right)


PATH = re.compile(r"\$((?:\.[A-Za-z_][A-Za-z0-9_]*|\[(?:[0-9]+|\*)\])*)\Z")
TOKEN = re.compile(r"\.([A-Za-z_][A-Za-z0-9_]*)|\[([0-9]+|\*)\]")


def select(document, path):
    if not isinstance(path, str) or len(path) > 2000 or not PATH.fullmatch(path):
        raise Unverifiable("unsupported JSON path")
    if (path == "$.body" or path.startswith(("$.body.", "$.body["))) and not (isinstance(document, dict) and "body" in document):
        path = "$" + path[6:]
    values, projected = [document], False
    for match in TOKEN.finditer(path[1:]):
        next_values = []
        for value in values:
            if match[1] is not None:
                if not isinstance(value, dict) or match[1] not in value:
                    raise KeyError("response property absent: " + match[1])
                next_values.append(value[match[1]])
            else:
                if not isinstance(value, list):
                    raise KeyError("response property is not an array")
                if match[2] == "*":
                    next_values.extend(value)
                elif int(match[2]) >= len(value):
                    raise KeyError("array index absent")
                else:
                    next_values.append(value[int(match[2])])
        projected |= match[2] == "*"
        values = next_values
    return values if projected else values[0]


def target(check):
    path = check.get("path")
    if check["kind"] in {"JSON_CONTAINS", "JSON_CONTAINS_CONTEXT"}:
        ref = check.get("expected")
        field = ref.get("field") if isinstance(ref, dict) else None
        if field:
            if "[*]" in path:
                raise Unverifiable("legacy field projection with wildcard")
            return path + "[*]." + field
        return path if "[*]" in path else path + "[*]"
    return path


def expected_value(check, context):
    if check["kind"].endswith("_CONTEXT"):
        ref = check.get("expected")
        if not isinstance(ref, dict) or ref.get("key") not in context:
            raise Unverifiable("independent oracle context is unavailable")
        return context[ref["key"]]
    if "expected" not in check:
        raise ValueError("missing expected value")
    return check["expected"]


def schema_accepts(schema, value):
    """Small fail-closed JSON Schema subset for fixture and native response checks."""
    supported = {"type", "properties", "required", "items", "const", "enum", "minimum", "maximum", "minItems", "maxItems", "additionalProperties", "nullable", "description", "title"}
    if not isinstance(schema, dict) or any(k not in supported and not k.startswith("x-") for k in schema):
        raise Unverifiable("unsupported JSON schema keyword")
    if value is None and schema.get("nullable"):
        return True
    types = {"null": value is None, "boolean": isinstance(value, bool), "string": isinstance(value, str),
             "object": isinstance(value, dict), "array": isinstance(value, list),
             "number": isinstance(value, (int, float)) and not isinstance(value, bool),
             "integer": isinstance(value, (int, float)) and not isinstance(value, bool) and float(value).is_integer()}
    wanted = schema.get("type")
    if wanted and not any(types.get(t, False) for t in (wanted if isinstance(wanted, list) else [wanted])):
        return False
    if "const" in schema and not equal(schema["const"], value):
        return False
    if "enum" in schema and not any(equal(v, value) for v in schema["enum"]):
        return False
    if types["number"] and (value < schema.get("minimum", float("-inf")) or value > schema.get("maximum", float("inf"))):
        return False
    if isinstance(value, dict):
        if any(key not in value for key in schema.get("required", [])):
            return False
        if schema.get("additionalProperties") is False and set(value) - set(schema.get("properties", {})):
            return False
        additional = schema.get("additionalProperties")
        if isinstance(additional, dict) and not all(schema_accepts(additional, value[key]) for key in set(value) - set(schema.get("properties", {}))):
            return False
        return all(schema_accepts(sub, value[key]) for key, sub in schema.get("properties", {}).items() if key in value)
    if isinstance(value, list):
        return len(value) >= schema.get("minItems", 0) and len(value) <= schema.get("maxItems", float("inf")) and ("items" not in schema or all(schema_accepts(schema["items"], v) for v in value))
    return True


def evaluate(check, body, status, context):
    """Return a fresh verdict, including explicit missing/null and strict scalar types."""
    try:
        kind = check["kind"]
        if kind == "STATUS_EQUALS":
            actual, expected = int(status), expected_value(check, context)
            passed = equal(actual, expected)
        elif kind == "SCHEMA_CONFORMS":
            actual, expected = body, expected_value(check, context)
            passed = schema_accepts(expected, actual)
        else:
            actual = select(body, target(check))
            if kind == "JSON_EXISTS":
                expected = "present"
                passed = not ("[*]" in check["path"] and actual == [])
            else:
                expected = expected_value(check, context)
                if kind in {"JSON_EQUALS", "JSON_EQUALS_CONTEXT"}:
                    passed = equal(actual, expected)
                elif kind in {"JSON_CONTAINS", "JSON_CONTAINS_CONTEXT"}:
                    if not isinstance(actual, list) or any(isinstance(v, (dict, list)) for v in actual):
                        raise ValueError("membership needs a scalar property array")
                    passed = any(equal(v, expected) for v in actual)
                else:
                    raise Unverifiable("unsupported assertion: " + kind)
        return {"id": check.get("id"), "result": "PASS" if passed else "FAIL", "actual": actual, "expected": expected, "actualPresent": True}
    except Unverifiable as error:
        return {"id": check.get("id"), "result": "INCONCLUSIVE", "reason": str(error)}
    except (KeyError, TypeError, ValueError, IndexError) as error:
        return {"id": check.get("id"), "result": "FAIL", "actualPresent": False, "reason": str(error)}


def outcome_rule(rule, body, status, context, state=None):
    """Evaluator-owned behavior rules, including same-object and universal constraints."""
    try:
        def from_context(key):
            if key not in context:
                raise Unverifiable("independent rule context unavailable")
            return context[key]
        kind = rule["kind"]
        if kind == "assertion":
            return evaluate(rule["assertion"], body, status, context)["result"]
        value = select(state if kind == "state" else body, rule["path"])
        if kind in {"all_match", "any_match"}:
            if not isinstance(value, list) or (rule.get("nonempty", True) and not value):
                return "FAIL"
            def match(item):
                return all(equal(select(item, "$" + ("." if not key.startswith("[") else "") + key),
                                 from_context(ref["context"]) if isinstance(ref, dict) and "context" in ref else ref)
                           for key, ref in rule["fields"].items())
            return "PASS" if (all(match(v) for v in value) if kind == "all_match" else any(match(v) for v in value)) else "FAIL"
        expected = from_context(rule["context"]) if "context" in rule else rule["expected"]
        if kind == "count":
            value = len(value)
        elif kind not in {"equals", "state"}:
            raise Unverifiable("unknown outcome rule")
        return "PASS" if equal(value, expected) else "FAIL"
    except Unverifiable:
        return "INCONCLUSIVE"
    except (KeyError, TypeError, ValueError):
        return "FAIL"


def resolve_inputs(inputs, context):
    resolved = {}
    for key, binding in inputs.items():
        if binding["source"] == "literal":
            resolved[key] = deepcopy(binding.get("value"))
        elif binding["source"] == "context" and binding.get("value") in context:
            resolved[key] = deepcopy(context[binding["value"]])
        else:
            raise Unverifiable("unavailable input: " + key)
    return resolved
