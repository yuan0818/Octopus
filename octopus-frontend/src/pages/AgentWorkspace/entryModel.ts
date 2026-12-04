import type { AgentContext, BuiltinTask } from '../../api/agentWorkspace';
import type { Flow } from '../../api/businessTesting';
import { builtinTasks, canonicalTask } from './builtinTasks.ts';
export type RepositoryAgentTask = Extract<BuiltinTask, 'ANALYZE_REPOSITORY' | 'QUERY_REPOSITORY'>;
export interface AgentEntryDraft { context: AgentContext; goal: string; task: BuiltinTask | null; draft?: Flow }
const defaults: Partial<Record<BuiltinTask, string>> = {
  GENERATE_API_DOCS: '从当前版本源码生成 API 文档，保存参数、响应结构、状态码和源码依据，明确未解析项，供测试用例生成复用。',
  GENERATE_CASES: '根据业务目标生成测试用例，补齐所需步骤、参数和预期，保留已有人工配置，列出覆盖缺口。',
  CREATE_FLOW: '从仓库和业务目标规划流程并生成测试用例。',
  EVOLVE_FLOW: '根据目标版本的契约或业务变化更新已有流程并生成用例，保留人工配置。',
  FILL_FLOW: '补齐当前流程的参数、数据传递和预期，保留人工配置并生成用例。',
  REVIEW_CODE: '审查所选入口及其调用链的正确性、异常处理和风险，提供源码证据、影响与修复建议，并说明覆盖缺口。',
  ANALYZE_REPOSITORY: '分析仓库的业务职责、关键行为和跨模块关系，保留源码证据、例外和待确认项，最终归纳全部模块。',
  QUERY_REPOSITORY: '根据当前版本已采用的背景，说明主要业务规则、入口要求与源码依据，并列出待确认项。',
  REGRESSION: '分析这次版本变更影响哪些测试，给出依据；确认环境后执行回归，并汇总结果和覆盖缺口。',
};
// Links prepare drafts only. They never create a session or execute a task.
export function agentTaskPath(task: BuiltinTask, search = '') {
  const input = new URLSearchParams(search); const output = new URLSearchParams({ task });
  for (const key of ['repository', 'module', 'branch', 'commit', 'baseCommit', 'flowId', 'flowRevision', 'scenarioId', 'runId', 'testPointId', 'environment']) {
    const value = input.get(key); if (value) output.set(key, value);
  }
  if (task === 'REGRESSION' && input.get('targetCommit')) output.set('commit', input.get('targetCommit')!);
  return `/agent?${output}`;
}
export function repositoryAgentPath(task: RepositoryAgentTask, search = '') {
  const input = new URLSearchParams(search); const scope = new URLSearchParams();
  for (const key of ['repository', 'module', 'branch', 'commit']) { const value = input.get(key); if (value) scope.set(key, value); }
  return agentTaskPath(task, scope.toString());
}
export function readAgentEntry(search = '', state?: unknown, sessionId?: string): AgentEntryDraft {
  const empty: AgentEntryDraft = { context: { repository: null, environment: 'test' }, goal: '', task: null };
  if (sessionId) return empty;
  const handoff = state && typeof state === 'object' ? state as Partial<AgentEntryDraft> : {};
  const params = new URLSearchParams(search); const value = params.get('task') || handoff.task;
  const task = builtinTasks.find(t => t.id === canonicalTask(value))?.id || null;
  const stateGoal = typeof handoff.goal === 'string' ? handoff.goal : '';
  if (!task) return { ...empty, context: handoff.context || empty.context, draft: handoff.draft, goal: stateGoal };
  const context = { ...empty.context, ...handoff.context };
  const repositoryKey = params.get('repository'); const module = repositoryKey ? params.get('module') : null;
  if (repositoryKey) context.repository = { repositoryKey, branch: params.get('branch') || '', commitId: params.get('commit') || '', modulePaths: module ? [module] : undefined };
  for (const key of ['flowId', 'scenarioId', 'runId', 'testPointId', 'environment'] as const) { const value = params.get(key); if (value) context[key] = value; }
  const revision = params.get('flowRevision');
  if (revision !== null && /^\d+$/.test(revision) && Number.isSafeInteger(Number(revision))) context.flowRevision = Number(revision);
  if (params.get('baseCommit')) context.baseCommitId = params.get('baseCommit');
  const goal = defaults[value as BuiltinTask] || defaults[task] || '';
  return { context, goal: stateGoal || `${module ? `重点关注模块：${module}。\n` : ''}${goal}`, task, ...(handoff.draft ? { draft: handoff.draft } : {}) };
}
