type PropertyAssertion = { kind: string; path?: string | null; expected?: unknown };
export const isMembership = (kind: string) => kind === 'JSON_CONTAINS' || kind === 'JSON_CONTAINS_CONTEXT';

export function assertionTargetPath(a: PropertyAssertion): string {
  const path = a.path || '';
  const ref = a.expected as { field?: string | null } | null;
  if (a.kind === 'JSON_CONTAINS_CONTEXT' && ref?.field) return `${path}[*].${ref.field}`;
  return isMembership(a.kind) && path && !path.includes('[*]') ? `${path}[*]` : path;
}

// Keep in-progress input unchanged; only render an existing legacy field as its full path.
export function assertionEditorPath(a: PropertyAssertion): string {
  const ref = a.expected as { field?: string | null } | null;
  return a.kind === 'JSON_CONTAINS_CONTEXT' && ref?.field ? assertionTargetPath(a) : a.path || '';
}

export function assertionTargetIssue(a: PropertyAssertion): string | undefined {
  if (!['JSON_EQUALS', 'JSON_EQUALS_CONTEXT', 'JSON_CONTAINS', 'JSON_CONTAINS_CONTEXT', 'JSON_EXISTS'].includes(a.kind)) return;
  const raw = a.path || '';
  const ref = a.expected as { field?: string | null; type?: string } | null;
  if (!/^\$(?:\.[A-Za-z_][A-Za-z0-9_]*|\[(?:[0-9]+|\*)\])*$/.test(raw)) return '断言路径只能使用属性、数组下标或 [*]';
  if (a.kind.endsWith('_CONTEXT') && ref?.field && (a.kind !== 'JSON_CONTAINS_CONTEXT' || raw.includes('[*]') || !/^[A-Za-z_][A-Za-z0-9_]*$/.test(ref.field))) return '请将比较属性写入路径，勿同时填写通配路径和旧 field';
  if (raw.includes('[*]') && !isMembership(a.kind) && a.kind !== 'JSON_EXISTS') return '数组属性匹配请选择“至少一项等于”，单字段相等不接受 [*]';
  if (isMembership(a.kind) && (a.kind.endsWith('_CONTEXT') ? ['object', 'array'].includes(ref?.type || '') : a.expected !== null && typeof a.expected === 'object')) return '包含判断需要具体属性值，不能比较整个对象或数组';
}
