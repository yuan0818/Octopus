import axios from 'axios';
import type { ContextScope } from './projectContext';
const http = axios.create({ baseURL: '/business-testing/api/business-testing/requirements', timeout: 270000 });
export interface RequirementClause { id: string; text: string }
export interface RequirementLink { scope: ContextScope; operationRef: string; clauseIds: string[]; state: 'CONFIRMED' | 'CANDIDATE'; reason: string }
export interface RequirementSave { id?: string; expectedRevision?: number; repositoryKey: string; title: string; sourceType: string; sourceKey: string; sourceUrl: string; originalText: string; state: string; clauses: RequirementClause[]; links: RequirementLink[] }
export interface RequirementVersion extends Omit<RequirementSave, 'id' | 'expectedRevision'> { id: string; revision: number; createdAt: string; digest: string }
export interface ClauseEvidence { ref: string; requirementId: string; revision: number; title: string; clauseId: string; text: string; sourceType: string; sourceKey: string; sourceUrl: string; digest: string; operationRefs: string[] }
export interface RequirementSnapshot { scope: ContextScope; state: string; clauses: ClauseEvidence[] }
export interface RequirementBinding { clauseRef: string; callId: string; checkIds: string[]; explanation: string; implementationConflict: string }
export interface RequirementIntent { requirementSnapshot?: RequirementSnapshot | null; requirementChecks?: RequirementBinding[] | null; calls: { id: string; operationRef: string; expectedStatus: number; checks: { id: string; kind: string; path: string | null; expectedJson: string }[] }[] }
export interface RequirementReport { state: string; snapshot: RequirementSnapshot | null; clauses: { clause: ClauseEvidence; state: string; checks: { callId: string; operationRef: string; checkId: string; kind: string; path: string | null; expected: unknown; result: string; observations: { expected?: unknown; actual: unknown; actualPresent: boolean; result: string; valueCapture?: string | null }[] }[]; conflicts: string[] }[] }
export interface RequirementMatch { method: string; path: string; operationRef: string; clauseIds: string[]; reason: string }
export const requirementApi = {
  list: (repositoryKey: string) => http.get<RequirementVersion[]>('', { params: { repositoryKey } }).then(r => r.data),
  get: (id: string, revision?: number) => http.get<RequirementVersion>(`/${encodeURIComponent(id)}`, { params: { revision } }).then(r => r.data),
  save: (value: RequirementSave) => http.post<RequirementVersion>('', value).then(r => r.data),
  recommend: (id: string, scope: ContextScope) => http.post<{ matches: RequirementMatch[]; model: string }>(`/${encodeURIComponent(id)}/recommend`, { scope }).then(r => r.data),
  impact: (id: string) => http.get<{ flowId: string; flowRevision: number; testPointId: string; title: string; clauseRef: string; needsReview: boolean }[]>(`/${encodeURIComponent(id)}/impact`).then(r => r.data),
};
export const requirementEdit = (v: RequirementVersion): RequirementSave => ({ id: v.id, expectedRevision: v.revision, repositoryKey: v.repositoryKey, title: v.title, sourceType: v.sourceType, sourceKey: v.sourceKey, sourceUrl: v.sourceUrl, originalText: v.originalText, state: v.state, clauses: v.clauses, links: v.links });
