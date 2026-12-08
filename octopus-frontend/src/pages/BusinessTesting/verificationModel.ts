import type { Binding } from "../../api/businessTesting";
import type { VerificationPlan, VerificationValue } from "../../api/verification";
export function verificationValues(p: VerificationPlan): VerificationValue[] {
  return [...(p.sql?.where.map(f => f.value).filter((v): v is Binding => v !== null) || []), ...(p.redis ? [p.redis.key] : []), ...(p.kafka ? [p.kafka.key] : []), ...(p.expect.value ? [p.expect.value] : [])];
}
export const unaryExpectations = ["EXISTS", "IS_NULL", "NOT_EXISTS"];
export function expectationValueLabel(p: VerificationPlan): string {
  if (unaryExpectations.includes(p.expect.operator)) return "";
  const value=p.expect.value;
  return value?.source === "response" ? `本次 API 响应 ${String(value.value)}`
    : value?.source === "context" ? `流程数据 ${String(value.value)}` : JSON.stringify(value?.value) ?? "";
}
export const expectationLabels: Record<string, string> = { EQ: "等于", NE: "不等于", GT: "大于", GE: "大于等于", LT: "小于", LE: "小于等于", EXISTS: "字段存在且非空", IS_NULL: "字段存在且为 null", NOT_EXISTS: "字段不存在" };
export function expectationOperators(p: VerificationPlan): string[] {
  if (p.expect.value?.source === "response") return ["EQ"];
  if (p.redis?.command === "EXISTS") return ["EQ", "NE"];
  if (p.redis?.command === "TTL" || p.sql?.count || p.sql && p.expect.path === "$.rowCount") return ["EQ", "NE", "GT", "GE", "LT", "LE"];
  return Object.keys(expectationLabels);
}
export function redisCommand(p: VerificationPlan, command: string): Partial<VerificationPlan> {
  if (!p.redis) return {};
  return { redis: { ...p.redis, command, field: command === "HGET" ? p.redis.field || "" : null },
    ...(command === "EXISTS" ? { expect: { path: "$.value", operator: "EQ", value: { source: "literal" as const, value: true } } }
      : command === "TTL" ? { expect: { path: "$.value", operator: "GT", value: { source: "literal" as const, value: 0 } } } : {}) };
}
