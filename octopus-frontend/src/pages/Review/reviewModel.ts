import type { ReviewResponse } from '../../types';

export type FindingDecision = 'PENDING' | 'ACCEPTED' | 'REJECTED';
export interface ReviewFinding {
  id: number; sessionId: string; findingText: string; suggestion?: string; severity: string; category: string;
  requirementId?: string; requirementTitle?: string; passed?: boolean | null; codeReferences?: string | string[];
  decision?: FindingDecision; decisionReason?: string | null; decisionVersion: number; decidedAt?: string | null;
}
export interface ReviewSessionRecord {
  id: string; projectId: string; anchorClass: string; anchorMethod: string; strategy?: string;
  commitId?: string | null; fullReport?: string | ReviewResponse; model?: string; status: string;
  summary?: string; errorMessage?: string; createdAt: string; durationMs?: number;
}
export const decisionLabels: Record<FindingDecision, string> = { PENDING: '待处理', ACCEPTED: '已采纳', REJECTED: '已拒绝' };
export const decisionColors: Record<FindingDecision, string> = { PENDING: 'default', ACCEPTED: 'green', REJECTED: 'orange' };
export const sessionLabels: Record<string, string> = { COMPLETED: '已完成', FAILED: '失败', PENDING: '等待中', IN_PROGRESS: '进行中' };
export const sessionColors: Record<string, string> = { COMPLETED: 'green', FAILED: 'red', PENDING: 'default', IN_PROGRESS: 'processing' };
export const findingDecision = (finding: ReviewFinding): FindingDecision => finding.decision || 'PENDING';
export function decisionCounts(findings: ReviewFinding[]) {
  return findings.reduce((counts, finding) => { counts[findingDecision(finding)]++; return counts; }, { PENDING: 0, ACCEPTED: 0, REJECTED: 0 });
}
export function findingReferences(value: ReviewFinding['codeReferences']): string[] {
  try { const refs: unknown = typeof value === 'string' ? JSON.parse(value) : value; return Array.isArray(refs) ? refs.filter((s): s is string => typeof s === 'string') : []; } catch { return value ? [String(value)] : []; }
}
export function readReviewReport(record: ReviewSessionRecord): ReviewResponse | null {
  try { const report = typeof record.fullReport === 'string' ? JSON.parse(record.fullReport) : record.fullReport;
    return report?.summary && Array.isArray(report.issues) ? report : null;
  } catch { return null; }
}
export function decisionRequest(finding: ReviewFinding, decision: FindingDecision, reason = '') {
  const note = reason.trim();
  if (!['PENDING', 'ACCEPTED', 'REJECTED'].includes(decision)) throw new Error('处理状态无效');
  if (decision === 'REJECTED' && !note) throw new Error('请填写拒绝原因');
  if (note.length > 2000) throw new Error('处理说明不能超过 2000 字');
  return { findingId: finding.id, sessionId: finding.sessionId, decision, reason: decision === 'PENDING' ? '' : note, expectedVersion: finding.decisionVersion };
}
