import type { CodePath, EndpointInfo, ImpactPaths, MethodNodeInfo } from '../../types';

export function methodKey(method: MethodNodeInfo): string {
  return method.signature || `${method.qualifiedClassName}.${method.methodName}(${(method.parameterTypes || []).join(',')})`;
}

export function relatedApis(data: ImpactPaths, catalog: EndpointInfo[]): EndpointInfo[] {
  const canonical = (signature: string) => signature.replace(/\s+/g, '');
  const reachable = new Set([methodKey(data.anchor), ...data.upstreamPaths.flatMap(p => p.steps.map(s => methodKey(s.method)))].map(canonical));
  return catalog.filter(api => reachable.has(canonical(api.signature)));
}

export function relationGraph(data: ImpactPaths, expandUpstream: boolean, expandDownstream: boolean) {
  const root = methodKey(data.anchor);
  const nodes = new Map<string, { id: string; method: MethodNodeInfo; level: number }>();
  const edges = new Map<string, { id: string; source: string; target: string; callType: string; lineNumber: number }>();
  nodes.set(root, { id: root, method: data.anchor, level: 0 });
  function add(paths: CodePath[], upstream: boolean, expanded: boolean) {
    for (const path of paths) {
      const anchor = path.steps.findIndex(s => methodKey(s.method) === root);
      if (anchor < 0) continue;
      const steps = upstream ? path.steps.slice(expanded ? 0 : Math.max(0, anchor - 1), anchor + 1)
        : path.steps.slice(anchor, expanded ? undefined : anchor + 2);
      steps.forEach((step, index) => {
        const id = methodKey(step.method);
        const level = upstream ? index - steps.length + 1 : index;
        const existing = nodes.get(id);
        if (!existing || Math.abs(level) < Math.abs(existing.level)) nodes.set(id, {id, method: step.method, level});
        if (index === 0) return;
        const source = methodKey(steps[index - 1].method);
        const edgeId = JSON.stringify([source, id, step.callType, step.lineNumber]);
        edges.set(edgeId, {id:edgeId, source, target:id, callType:step.callType, lineNumber:step.lineNumber});
      });
    }
  }
  add(data.upstreamPaths, true, expandUpstream); add(data.downstreamPaths, false, expandDownstream);
  const levels = new Map<number, string[]>();
  for (const node of nodes.values()) levels.set(node.level, [...(levels.get(node.level) || []), node.id]);
  return {
    nodes: [...nodes.values()].map(n => ({...n, position:{x:n.level * 350, y:(levels.get(n.level)!.indexOf(n.id) - (levels.get(n.level)!.length - 1) / 2) * 112}})),
    edges: [...edges.values()],
  };
}
