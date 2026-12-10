import axios from 'axios';
import type { ContextScope } from './projectContext';
import type { Flow, FlowRevision, OrderedPlanCandidate, PlanningDocument } from './businessTesting';

const http = axios.create({ baseURL: '/business-testing/api/business-testing/agent', timeout: 130000 });
export type BuiltinTask = 'GENERATE_API_DOCS' | 'REVIEW_CODE' | 'CREATE_FLOW' | 'EVOLVE_FLOW' | 'FILL_FLOW' | 'GENERATE_CASES' | 'RUN_SCENARIO' | 'DIAGNOSE_RUN' | 'ANALYZE_REPOSITORY' | 'QUERY_REPOSITORY' | 'REGRESSION';
export interface SkillContract {
  intent: string; primaryAction: string; allowedActions: string[]; requiredContext: string[]; workflow: string[];
  expectedArtifacts: string[]; acceptanceCriteria: string; maxSteps: number;
}
export interface AgentCapability { id: string; name: string; description: string; revision: number; instructions: string;
  references: {title: string; content: string; type: string}[]; execution: SkillContract }
export interface ReviewTarget { projectId: number; className: string; methodName: string }
export interface AgentContext {
  reviewTarget?: ReviewTarget | null;
  repository: ContextScope | null; flowId?: string | null; flowRevision?: number | null;
  scenarioId?: string | null; runId?: string | null; environment: string; model?: string | null;
  testPointId?: string | null; baseCommitId?: string | null;
}
export interface AgentMessage { id: string; role: 'user' | 'assistant'; content: string; createdAt: string; files: string[]; turnId: string }
export interface AgentMemory { id: string; content: string; context: AgentContext; sourceSessionId: string; sourceMessageId: string; state: string; createdAt: string; supersedes?: string; scope?: 'PROJECT' | 'VERSION'; kind?: string; evidenceIds?: string[] }
export interface WorkingMemory { revision: number; throughMessageId: string; sourceMessageIds: string[]; model: string; updatedAt: string; inputTokens: number; outputTokens: number; content: { summary: string; constraints: { text: string; sourceMessageIds: string[] }[]; decisions: { text: string; sourceMessageIds: string[] }[]; openQuestions: { text: string; sourceMessageIds: string[] }[] } }
export interface AgentTask { id: string; plan: { action: string; goal: string; reason: string }; state: string; childId?: string; result?: string; executionApproved: boolean; precisionSelection?: { digest: string; impact: { testPoints: { flowId: string; flowRevision: number; testPointId: string; reason: string }[] }; assessment: Record<string, unknown> }; policy?: { phase: string; validator: string; completion: string; observation: boolean; automaticRetry: boolean }; recoveryAttempts?: number }
export interface AgentTurn {
  id: string; goal: string; context: AgentContext; state: string; phase: string; error?: string;
  delivery?: { state: string; total: number; reviewable: number; executed: boolean };
  plan?: { intent: string; reply: string; tasks: AgentTask['plan'][]; memorySuggestions: string[] };
  documents?: PlanningDocument[];
  builtinTask?: BuiltinTask | null;
  skill?: AgentCapability;
  drafts?: OrderedPlanCandidate[];
  draft?: OrderedPlanCandidate;
  memoryContext?: { workingMemory?: WorkingMemory; budget?: { inputTokens: number; estimatedTokens: number; compactionRevision: number }; runtimeContext?: { sessionId: string; turnId: string; context: AgentContext } };
  tasks: AgentTask[]; recalledMemories: AgentMemory[]; events: { at: string; phase: string; message: string }[];
}
export interface AgentArtifact { id: string; kind: string; title: string; data: Record<string, unknown>; createdAt: string }
export interface AgentSession {
  id: string; title: string; revision: number; archived: boolean; context: AgentContext; createdAt: string; updatedAt: string;
  workingMemory?: WorkingMemory;
  messages: AgentMessage[]; documents: PlanningDocument[]; turns: AgentTurn[]; artifacts: AgentArtifact[];
  drafts?: OrderedPlanCandidate[];
  draft?: OrderedPlanCandidate; baseline?: Flow; applied?: FlowRevision; appliedCases?: Record<string, FlowRevision>;
}
export interface AgentSummary { id: string; title: string; updatedAt: string; state: string; archived: boolean; context: AgentContext }
export const agentWorkspace = {
  skills: () => http.get<AgentCapability[]>('/skills').then(r => r.data),
  sessions: (archived = false, page = 0) => http.get<AgentSummary[]>('/sessions', { params: { archived, page } }).then(r => r.data),
  create: (body: { id: string; title?: string; context: AgentContext; draft?: Flow }) => http.post<AgentSession>('/sessions', body).then(r => r.data),
  get: (id: string) => http.get<AgentSession>(`/sessions/${id}`).then(r => r.data),
  send: (id: string, body: { requestId: string; revision: number; content: string; context: AgentContext; documents: PlanningDocument[]; builtinTask?: BuiltinTask | null }) => http.post<AgentSession>(`/sessions/${id}/messages`, body).then(r => r.data),
  command: (id: string, action: string, body: { revision: number; taskId?: string; title?: string; archived?: boolean }) => http.post<AgentSession>(`/sessions/${id}/commands/${action}`, body).then(r => r.data),
  apply: (id: string, revision: number, flowId?: string) => http.post<AgentSession>(`/sessions/${id}/apply`, { revision, taskId: flowId }).then(r => r.data),
  memories: (id: string, all = false) => http.get<AgentMemory[]>(`/sessions/${id}/memories`, { params: { all } }).then(r => r.data),
  remember: (id: string, body: { content: string; sourceMessageId: string; replaces?: string; scope?: 'PROJECT' | 'VERSION' }) => http.post<AgentMemory>(`/sessions/${id}/memories`, body).then(r => r.data),
  retire: (id: string, memoryId: string) => http.post(`/sessions/${id}/memories/${memoryId}/retire`),
};
