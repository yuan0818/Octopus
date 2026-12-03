import type { AgentContext, BuiltinTask, AgentCapability } from '../../api/agentWorkspace';

export const builtinTasks: { id: BuiltinTask; label: string; description: string; keywords: string }[] = [
  { id: 'REVIEW_CODE', label: '代码审查', description: '审查指定版本的入口与调用链，保留问题证据和建议', keywords: 'review code 审查 评审 风险' },
  { id: 'CREATE_FLOW', label: '新建链路', description: '从仓库和业务目标开始规划', keywords: 'create plan new' },
  { id: 'EVOLVE_FLOW', label: '演进链路', description: '适配契约变更，扩展或调整业务步骤', keywords: 'evolve extend update 扩展覆盖 契约变更' },
  { id: 'FILL_FLOW', label: '补全链路', description: '补齐当前链路的参数与预期', keywords: 'fill 补全参数' },
  { id: 'GENERATE_CASES', label: '生成用例', description: '读取 API 实现设计测试，或扩展已有链路用例', keywords: 'generate cases 测试覆盖' },
  { id: 'RUN_SCENARIO', label: '运行测试', description: '执行已有场景，发送业务请求前需确认', keywords: 'run verify 执行测试' },
  { id: 'DIAGNOSE_RUN', label: '诊断运行', description: '结合运行证据定位问题并给出建议', keywords: 'diagnose debug 失败 排查' },
  { id: 'ANALYZE_REPOSITORY', label: '分析仓库', description: '分析指定版本的仓库业务背景', keywords: 'analyze repository repo' },
  { id: 'REGRESSION', label: '变更回归', description: '分析变更影响，确认后批量执行并汇总结果', keywords: 'regression impact 版本比较 批量回归' },
  { id: 'QUERY_REPOSITORY', label: '查询背景', description: '查询已采用的仓库背景知识', keywords: 'query knowledge repository' },
];
export const builtinTaskLabel = (id?: BuiltinTask | null) => builtinTasks.find(task => task.id === id)?.label;
export function filterBuiltinTasks(query: string, tasks = builtinTasks) {
  const needle = query.toLocaleLowerCase();
  return tasks.filter(task => `${task.label} ${task.description} ${task.keywords} ${task.id}`.toLocaleLowerCase().includes(needle));
}
export interface TaskMention { start: number; end: number; query: string }
export function taskMentionAt(value: string, caret: number): TaskMention | null {
  if (caret < 0 || caret > value.length || /[\p{L}\p{N}_-]/u.test(value[caret] || '')) return null;
  const match = /(?:^|[\s（(])@([\p{L}\p{N}_-]*)$/u.exec(value.slice(0, caret));
  return match ? { start: caret - match[1].length - 1, end: caret, query: match[1] } : null;
}
export function removeTaskMention(value: string, mention: TaskMention | null) {
  return mention ? value.slice(0, mention.start) + value.slice(mention.end) : value;
}
export function builtinTaskRequirement(task: BuiltinTask | null, context: AgentContext, hasFlow: boolean) {
  if (!task) return '';
  if (task === 'CREATE_FLOW' && hasFlow) return '已有链路请使用 @演进链路；新建链路可开启新会话或取消关联链路。';
  if (['REVIEW_CODE', 'CREATE_FLOW', 'ANALYZE_REPOSITORY', 'QUERY_REPOSITORY', 'REGRESSION'].includes(task) && !context.repository?.repositoryKey) return '请选择仓库、分支和提交。';
  if (context.repository?.repositoryKey && (!context.repository.branch || !/^[a-f0-9]{40}$/i.test(context.repository.commitId))) return '请选择完整的分支和提交。';
  if (task === 'REVIEW_CODE' && (!context.reviewTarget?.projectId || !context.reviewTarget.className || !context.reviewTarget.methodName)) return '请选择审查模块、类和方法。';
  if (task === 'REGRESSION' && (!/^[a-f0-9]{40}$/i.test(context.baseCommitId || '') || context.baseCommitId?.toLowerCase() === context.repository?.commitId.toLowerCase())) return '请选择不同的基线提交与目标提交。';
  if (task === 'REGRESSION' && !context.environment?.trim()) return '请选择回归测试环境。';
  if (['EVOLVE_FLOW', 'FILL_FLOW'].includes(task) && !hasFlow) return '请选择已有链路，或先规划链路草稿。';
  if (task === 'GENERATE_CASES' && !context.repository?.repositoryKey && (!context.flowId || context.flowRevision == null)) return '请选择仓库版本或已确认链路。';
  if (task === 'RUN_SCENARIO' && !context.scenarioId) return '请选择要执行的测试场景。';
  if (task === 'DIAGNOSE_RUN' && !context.runId) return '请选择要诊断的运行记录。';
  if (['FILL_FLOW', 'RUN_SCENARIO'].includes(task) && !context.environment?.trim()) return '请填写执行环境。';
  return '';
}

export function capabilityOptions(skills: AgentCapability[]) {
  return builtinTasks.filter(task => skills.some(capability => capability.id === task.id));
}
export function capabilityRequirement(skill: AgentCapability | undefined, context: AgentContext, hasFlow: boolean) {
  if(!skill)return '任务列表尚未加载，或该任务暂不可用。';
  const labels: Record<string,string> = {repository:'仓库、分支和提交',flow:'已有链路',savedFlow:'已保存的链路版本',scenario:'测试场景',run:'运行记录',environment:'环境',baseCommit:'基线提交',reviewTarget:'审查模块、类和方法'};
  const present: Record<string,boolean> = {repository:!!context.repository?.repositoryKey && !!context.repository.branch && /^[a-f0-9]{40}$/i.test(context.repository.commitId),
    reviewTarget:!!context.reviewTarget?.projectId && !!context.reviewTarget.className && !!context.reviewTarget.methodName,
    flow:hasFlow,savedFlow:!!context.flowId && context.flowRevision!=null,scenario:!!context.scenarioId,run:!!context.runId,environment:!!context.environment?.trim(),
    baseCommit:/^[a-f0-9]{40}$/i.test(context.baseCommitId||'') && !!context.repository && context.baseCommitId?.toLowerCase()!==context.repository.commitId.toLowerCase()};
  const missing=skill.execution.requiredContext.filter(key=>!present[key]);
  return missing.length ? `请选择${missing.map(key=>labels[key]||key).join('、')}。` : '';
}

export function skillRequiresModel(skill?: AgentCapability) {
  const workflow=skill?.execution.workflow;
  return !workflow?.length || workflow.some(action=>['REVIEW_CODE','PLAN_FLOW','FILL_FLOW','GENERATE_CASES','DIAGNOSE_RUN','ANALYZE_REPOSITORY','QUERY_REPOSITORY'].includes(action));
}
