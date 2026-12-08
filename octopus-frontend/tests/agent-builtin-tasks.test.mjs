import test from 'node:test';
import assert from 'node:assert/strict';
import { skillRequiresModel, capabilityOptions, capabilityRequirement, builtinTaskRequirement, filterBuiltinTasks, removeTaskMention, taskMentionAt } from '../src/pages/AgentWorkspace/builtinTasks.ts';

test('@ completion works at the caret and preserves surrounding goals', () => {
  const text = '请先 @诊断 这次订单失败';
  const mention = taskMentionAt(text, 6);
  assert.deepEqual(mention, { start: 3, end: 6, query: '诊断' });
  assert.equal(removeTaskMention(text, mention), '请先  这次订单失败');
  assert.deepEqual(filterBuiltinTasks(mention.query).map(t => t.id), ['DIAGNOSE_RUN']);
  assert.equal(taskMentionAt('@', 1)?.query, '');
  assert.equal(filterBuiltinTasks('GENERATE_CASES')[0].label, '生成用例');
});
test('email, URLs, escaped @ and incomplete caret tokens do not open task completion', () => {
  for (const text of ['user@example.com', 'https://example.com/@run', '\\@run', '输入@任务', '@任务。']) assert.equal(taskMentionAt(text, text.length), null);
  assert.equal(taskMentionAt('@diagnose', 4), null);
  assert.equal(taskMentionAt('@run', -1), null);
  assert.equal(filterBuiltinTasks('不存在的任务').length, 0);
  assert.equal(removeTaskMention('普通消息', null), '普通消息');
});
test('explicit tasks require appropriate objects without preventing ordinary discussion', () => {
  const context = { repository: null, environment: 'test' };
  assert.equal(builtinTaskRequirement(null, context, false), '');
  assert.match(builtinTaskRequirement('DIAGNOSE_RUN', context, false), /运行记录/);
  assert.equal(builtinTaskRequirement('DIAGNOSE_RUN', { ...context, runId: 'run-fixed' }, false), '');
  assert.match(builtinTaskRequirement('RUN_SCENARIO', context, false), /测试场景/);
  assert.match(builtinTaskRequirement('RUN_SCENARIO', { ...context, scenarioId: 'scenario', environment: '' }, false), /执行环境/);
  assert.match(builtinTaskRequirement('RUN_SCENARIO', { ...context, scenarioId: 'scenario', environment: null }, false), /执行环境/);
  assert.match(builtinTaskRequirement('FILL_FLOW', context, false), /已有流程/);
  assert.equal(builtinTaskRequirement('FILL_FLOW', context, true), '');
  assert.equal(builtinTaskRequirement('CREATE_FLOW', context, true), '');
  assert.match(builtinTaskRequirement('QUERY_REPOSITORY', context, false), /仓库/);
  const scoped = { ...context, repository: { repositoryKey: 'orders', branch: 'main', commitId: 'a'.repeat(40) } };
  assert.equal(builtinTaskRequirement('CREATE_FLOW', scoped, false), '');
  assert.match(builtinTaskRequirement('CREATE_FLOW', { ...scoped, repository: { ...scoped.repository, commitId: '' } }, false), /提交/);
});


test('task shortcuts expose built-in tasks without custom skill replacement', () => {
  const skill={id:'REGRESSION',name:'旧配置名称',description:'旧配置说明',revision:4,execution:{requiredContext:['repository','baseCommit','environment']}};
  const custom={...skill,id:'refund-knowledge',name:'退款知识'};
  assert.deepEqual(capabilityOptions([custom,skill]).map(t=>t.id),['REGRESSION']);
  assert.equal(capabilityOptions([skill])[0].label,'精准测试');
  assert.equal(filterBuiltinTasks('退款',capabilityOptions([custom,skill])).length,0);
  assert.match(capabilityRequirement(undefined,{environment:'test'},false),/不可用/);
  const context={repository:{repositoryKey:'orders',branch:'main',commitId:'a'.repeat(40)},baseCommitId:'A'.repeat(40),environment:'test'};
  assert.match(capabilityRequirement(skill,context,false),/基线/);
  assert.equal(capabilityRequirement(skill,{...context,baseCommitId:'b'.repeat(40)},false),'');
});


test('fixed workflows that generate content still require a model', () => {
  assert.equal(skillRequiresModel({execution:{workflow:['FILL_FLOW','CHECK_FLOW']}}),true);
  assert.equal(skillRequiresModel({execution:{workflow:['RUN_SCENARIO','OBSERVE_RUN']}}),false);
  assert.equal(skillRequiresModel({execution:{workflow:[]}}),true);
});

test('code review is discoverable by review and requires a fixed source entry',()=>{
  assert.deepEqual(filterBuiltinTasks('review').map(t=>t.id),['REVIEW_CODE']);
  const context={repository:{repositoryKey:'repo',branch:'main',commitId:'a'.repeat(40)},environment:''};
  assert.match(builtinTaskRequirement('REVIEW_CODE',context,false),/模块、类和方法/);
  const selected={...context,reviewTarget:{projectId:11,className:'demo.Controller',methodName:'submit'}};
  assert.equal(builtinTaskRequirement('REVIEW_CODE',selected,false),'');
  assert.equal(capabilityRequirement({execution:{requiredContext:['repository','reviewTarget']}},selected,false),'');
  assert.equal(skillRequiresModel({execution:{workflow:['REVIEW_CODE']}}),true);
});


test('generation is the only public flow task and accepts drafts without an environment', () => {
  for (const query of ['新建链路', '演进链路', '补全链路', 'generate cases']) {
    assert.deepEqual(filterBuiltinTasks(query).map(t => t.id), ['GENERATE_CASES']);
  }
  assert.deepEqual(capabilityOptions(['CREATE_FLOW','EVOLVE_FLOW','FILL_FLOW','GENERATE_CASES'].map(id=>({id}))).map(t=>t.id), ['GENERATE_CASES']);
  assert.equal(builtinTaskRequirement('GENERATE_CASES', { repository:null, environment:'' }, true), '');
  assert.match(builtinTaskRequirement('GENERATE_CASES', { repository:null }, false), /仓库版本或已有流程/);
});


test('API documentation is a fixed source-only workflow with a pinned repository', () => {
  assert.deepEqual(filterBuiltinTasks('生成API文档').map(t => t.id), ['GENERATE_API_DOCS']);
  assert.match(builtinTaskRequirement('GENERATE_API_DOCS', {repository:null}, false), /仓库/);
  assert.equal(builtinTaskRequirement('GENERATE_API_DOCS', {repository:{repositoryKey:'repo',branch:'main',commitId:'a'.repeat(40)}}, false), '');
  assert.equal(skillRequiresModel({execution:{workflow:['GENERATE_API_DOCS']}}), true);
});

test('precision testing keeps the regression alias and requires source investigation', () => {
  for (const query of ['精准测试', '变更回归', 'precision']) assert.deepEqual(filterBuiltinTasks(query).map(t => t.id), ['REGRESSION']);
  assert.equal(skillRequiresModel({execution:{workflow:['ANALYZE_IMPACT','GENERATE_API_DOCS','ASSESS_TEST_COVERAGE','FILL_TEST_GAPS','RUN_REGRESSION','OBSERVE_REGRESSION']}}), true);
  assert.equal(skillRequiresModel({execution:{workflow:['ANALYZE_IMPACT','RUN_REGRESSION','OBSERVE_REGRESSION']}}), false);
});
