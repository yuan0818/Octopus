#!/usr/bin/env python3
"""Independent graph oracle for the saved Octopus call-graph case, not a native adapter."""
import argparse
import base64
from collections import Counter
import json
from pathlib import Path
import subprocess
import urllib.parse
import urllib.request

PARAMETERS = {"className": "io.yuan.octopus.controller.AnalysisController",
              "methodName": "startLocalAnalysis", "branch": "self-validation",
              "commitId": "7eda852fd72e38fb60bf6db695158ff5100396de", "projectId": 8}
ANCHOR = """MATCH (n:MethodNode)
WHERE n.projectId=$projectId AND n.branch=$branch AND n.commitId=$commitId
  AND n.qualifiedClassName=$className AND n.methodName=$methodName
RETURN n.signature AS signature, n.projectId AS projectId LIMIT 2"""
EDGES = """MATCH (caller:MethodNode)-[r:CALLS]->(callee:MethodNode)
WHERE caller.projectId=$projectId AND caller.qualifiedClassName=$className AND caller.methodName=$methodName
  AND caller.branch=$branch AND callee.branch=$branch
  AND caller.commitId=$commitId AND callee.commitId=$commitId
RETURN callee.qualifiedClassName AS qualifiedClassName, callee.methodName AS methodName,
  coalesce(callee.parameterTypes,[]) AS parameterTypes,
  coalesce(r.callType,'DIRECT') AS callType, coalesce(r.lineNumber,0) AS lineNumber
LIMIT 201"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    info = json.loads(subprocess.check_output(["docker", "inspect", "octopus-neo4j"]))[0]
    env = dict(x.split("=", 1) for x in info["Config"]["Env"] if "=" in x)
    auth = base64.b64encode(env["NEO4J_AUTH"].replace("/", ":", 1).encode()).decode()

    def query(statement, parameters):
        request = urllib.request.Request("http://127.0.0.1:7474/db/neo4j/tx/commit",
            json.dumps({"statements": [{"statement": statement, "parameters": parameters}]}).encode(),
            {"Content-Type": "application/json", "Authorization": "Basic " + auth})
        with urllib.request.urlopen(request, timeout=30) as response:
            data = json.load(response)
        if data["errors"]:
            raise RuntimeError("Graph query failed: " + json.dumps(data["errors"]))
        result = data["results"][0]
        return [dict(zip(result["columns"], row["row"])) for row in result["data"]]

    def api(parameters):
        params = {k: v for k, v in parameters.items() if k != "projectId"}
        with urllib.request.urlopen("http://127.0.0.1:8080/api/query/callees?" + urllib.parse.urlencode(params), timeout=30) as response:
            data = json.load(response)
        if data.get("code") != 200 or data.get("success") is not True:
            raise RuntimeError("Business API failed")
        return data["data"]

    def normalized(rows):
        keys = ["qualifiedClassName", "methodName", "parameterTypes", "callType", "lineNumber"]
        return Counter(json.dumps({k: row.get(k) for k in keys}, sort_keys=True) for row in rows)

    anchor = query(ANCHOR, PARAMETERS)
    graph_before = query(EDGES, PARAMETERS)
    actual = api(PARAMETERS)
    checks = {"uniqueScopedAnchor": len(anchor) == 1, "nonemptyBoundedRelations": 0 < len(graph_before) < 201,
              "apiMatchesGraphMultiset": normalized(actual) == normalized(graph_before)}
    controls = {}
    for name, key, value in [("wrong_commit", "commitId", "0" * 40), ("wrong_branch", "branch", "__octopus_eval_absent_branch__")]:
        parameters = {**PARAMETERS, key: value}
        graph, http = query(EDGES, parameters), api(parameters)
        controls[name] = {"graph": graph, "api": http}
        checks[name] = not graph and not http
    graph_after = query(EDGES, PARAMETERS)
    checks["graphRelationsUnchanged"] = normalized(graph_before) == normalized(graph_after)
    evidence = {"status": "PASS" if all(checks.values()) else "FAIL", "scope": "INDEPENDENT_READ_ONLY_GRAPH_ORACLE",
                "nativeAgentSupport": False, "sourceFlowId": "octopus_self_validation_1m_20261204", "sourceRevision": 1,
                "parameters": PARAMETERS, "queries": {"anchor": ANCHOR, "edges": EDGES}, "anchor": anchor,
                "graphBefore": graph_before, "api": actual, "graphAfter": graph_after, "controls": controls, "checks": checks,
                "serverImage": info["Config"]["Image"]}
    (args.out / "evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps({"status": evidence["status"], "relations": len(graph_before), "checks": checks}))
    return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
