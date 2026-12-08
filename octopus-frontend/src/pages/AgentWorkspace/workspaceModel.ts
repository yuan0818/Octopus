import type { AgentContext, AgentSession, AgentTask, AgentTurn } from '../../api/agentWorkspace';
export const emptyAgentContext = (): AgentContext => ({ repository: null, environment: 'test' });
export const activeStates = new Set(['QUEUED', 'RUNNING']);
export const stateLabels: Record<string, string> = { IDLE: '待开始', QUEUED: '排队中', RUNNING: '处理中', READY: '本轮完成', NEEDS_INPUT: '待补充', WAITING_REVIEW: '待用例审阅', WAITING_EXECUTION: '待执行确认', PAUSED: '已暂停', FAILED: '未完成', PENDING: '待委派', COMPLETED: '已完成', BLOCKED: '待补充' };
export const actionLabels: Record<string, string> = { GENERATE_API_DOCS:'API 文档前置检查', DESIGN_CASES:'源码取证与测试设计', REVIEW_CODE:'代码审查', ANALYZE_IMPACT:'分析变更影响', ASSESS_TEST_COVERAGE:'评估属性与行为覆盖', FILL_TEST_GAPS:'补充缺口用例', RUN_REGRESSION:'执行精准测试', OBSERVE_REGRESSION:'汇总回归结果', PLAN_FLOW: '链路规划', FILL_FLOW: '契约与参数补全', CHECK_FLOW: '静态检查', GENERATE_CASES: '测试覆盖生成', RUN_SCENARIO: '场景执行', OBSERVE_RUN: '结果观察', DIAGNOSE_RUN: '运行诊断', ANALYZE_REPOSITORY: '仓库背景分析', QUERY_REPOSITORY: '背景知识查询' };
export const phaseLabels: Record<string, string> = { PLANNING: '规划', EXECUTING: '执行', OBSERVING: '结果判定', VALIDATING: '校验', REVIEWING: '审查与诊断', COMPLETED: '完成' };
export function workspacePhases(turn?: AgentTurn) {
  const phases = ['PLANNING'];
  for (const task of turn?.tasks || []) {
    const action = task.plan.action;
    const phase = task.policy?.phase || (action === 'CHECK_FLOW' ? 'VALIDATING' : ['OBSERVE_RUN','OBSERVE_REGRESSION'].includes(action) ? 'OBSERVING' : ['REVIEW_CODE','DIAGNOSE_RUN'].includes(action) ? 'REVIEWING' : 'EXECUTING');
    if (!phases.includes(phase)) phases.push(phase);
  }
  phases.push('COMPLETED');
  return phases;
}
export function currentTurn(session: AgentSession | null) { return session?.turns.at(-1); }
export function currentArtifacts(session: AgentSession | null) {
  const taskIds = new Set(currentTurn(session)?.tasks.map(task => task.id));
  return session?.artifacts.filter(artifact => taskIds.has(artifact.id)) || [];
}
export function currentTestDesign(session: AgentSession | null) {
  return currentArtifacts(session).findLast(artifact => artifact.kind === 'CASES' && Array.isArray(artifact.data.testItems));
}
export function contextReady(context: AgentContext) {
  return !context.repository || !context.repository.repositoryKey || !!(context.repository.branch && /^[a-f0-9]{40}$/i.test(context.repository.commitId));
}
export function taskLink(task: AgentTask): string | null {
  if (!task.childId) return null;
  if (['RUN_REGRESSION','OBSERVE_REGRESSION'].includes(task.plan.action)) return `/business-testing/results?view=batches&id=${encodeURIComponent(task.childId)}`;
  if (task.plan.action === 'REVIEW_CODE') return `/review?session=${encodeURIComponent(task.childId)}`;
  if (task.plan.action === 'ANALYZE_REPOSITORY') return `/background/tasks?task=${encodeURIComponent(task.childId)}`;
  if (task.plan.action === 'FILL_FLOW') return `/business-testing/tasks?fillTask=${encodeURIComponent(task.childId)}`;
  if (task.plan.action === 'RUN_SCENARIO') return `/business-testing/runs?runId=${encodeURIComponent(task.childId)}`;
  return null;
}
export function flowChanges(session: AgentSession): string[] {
  const before = session.baseline; const after = session.draft?.flow;
  if (!after) return [];
  if (!before) return [`新建流程，包含 ${after.nodes.length} 个接口调用`];
  const changes: string[] = [];
  const prior = new Map(before.nodes.map(n => [n.id, n]));
  const next = new Set(after.nodes.map(n => n.id));
  after.nodes.forEach(n => { const old = prior.get(n.id); if (!old) changes.push(`新增：${n.label}`);
    else if (old.operationRef !== n.operationRef) changes.push(`更新接口版本：${n.label}`);
    else if (JSON.stringify(old) !== JSON.stringify(n)) changes.push(`更新配置：${n.label}`); });
  before.nodes.filter(n => !next.has(n.id)).forEach(n => changes.push(`删除：${n.label}（连同该调用的覆盖与断言）`));
  if (JSON.stringify(before.steps) !== JSON.stringify(after.steps)) changes.push('步骤分组、执行模式或步骤断言已变化，请审阅串并行关系');
  if (JSON.stringify(before.testPoints) !== JSON.stringify(after.testPoints)) changes.push('测试点配置已变化，请核对断言与覆盖范围');
  if (JSON.stringify(before.nodes.map(n => n.id)) !== JSON.stringify(after.nodes.map(n => n.id))) changes.push('调用顺序或链路结构已变化');
  return changes.length ? changes : ['原链路结构与配置保持不变'];
}
