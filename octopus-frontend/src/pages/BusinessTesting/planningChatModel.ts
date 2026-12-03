import type { OrderedPlanCandidate, OrderedPlanRequest, PlanningDocument } from '../../api/businessTesting';
import type { ContextScope } from '../../api/projectContext';

export const PLANNING_FILE_ACCEPT = '.pdf,.docx,.md,.markdown,.txt,.json,.yaml,.yml,.csv,.tsv,.xml,.log';
export const PLANNING_MAX_FILES = 6;
export const PLANNING_MAX_BYTES = 5 * 1024 * 1024;
export const PLANNING_MAX_TEXT = 80000;

export interface PlanningMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  files?: string[];
  version?: number;
}

export function planningScopeReady(scope: ContextScope): boolean {
  return !scope.repositoryKey || !!(scope.branch && /^[a-f0-9]{40}$/i.test(scope.commitId));
}

export function planningRequest(text: string, operationRefs: string[], messages: PlanningMessage[], documents: PlanningDocument[], previousPlan?: OrderedPlanCandidate['plan'], scope?: ContextScope): OrderedPlanRequest {
  if (scope && !planningScopeReady(scope)) throw new Error('请选择仓库的分支和已分析提交');
  const history = messages.slice(-24).map(({ role, content }) => ({ role, content }));
  while (history.reduce((total, m) => total + m.content.length, 0) > 48000) history.shift();
  return {
    goal: text.trim() || '请根据上传的文件梳理业务目标并规划流程。',
    operationRefs: scope?.repositoryKey ? [] : [...operationRefs], history,
    documents: documents.map(({ name, size, content }) => ({ name, size, content })),
    ...(previousPlan ? { previousPlan } : {}),
    ...(scope?.repositoryKey ? { scope: { ...scope, modulePaths: scope.modulePaths ? [...scope.modulePaths] : undefined } } : {}),
  };
}

export function planningReply(candidate: OrderedPlanCandidate): string {
  return candidate.plan.reply?.trim() || [
    candidate.plan.steps.length ? `已整理「${candidate.plan.name}」的 ${candidate.plan.steps.length} 个步骤，请查看流程草稿。` : '我们可以先梳理业务目标，还需要补充以下信息。',
    ...candidate.plan.questions.slice(0, 5),
  ].join('\n\n').slice(0, 6000);
}

export function planningFileError(file: Pick<File, 'name' | 'size'>): string | null {
  const suffix = '.' + file.name.split('.').at(-1)?.toLowerCase();
  if (!PLANNING_FILE_ACCEPT.split(',').includes(suffix)) return '暂不支持此文件格式';
  if (!file.size) return '文件为空';
  if (file.size > PLANNING_MAX_BYTES) return '单个文件不能超过 5 MB';
  return null;
}
