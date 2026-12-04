import test from 'node:test';
import assert from 'node:assert/strict';
import { contextReady, flowChanges, taskLink, currentArtifacts, currentTestDesign, workspacePhases } from '../src/pages/AgentWorkspace/workspaceModel.ts';

test('current outputs belong to this turn, independent of artifact order or older drafts', () => {
  const oldFlow = { id:'old-flow', kind:'FLOW', data:{} };
  const oldDesign = { id:'old-cases', kind:'CASES', data:{ testItems:[{ id:'old' }] } };
  const currentDesign = { id:'current-cases', kind:'CASES', data:{ testItems:[{ id:'new' }] } };
  const session = { turns:[{ tasks:[{ id:'old-flow' }, { id:'old-cases' }] }, { tasks:[{ id:'current-cases' }] }], artifacts:[currentDesign, oldFlow, oldDesign] };
  assert.deepEqual(currentArtifacts(session), [currentDesign]);
  assert.equal(currentTestDesign(session), currentDesign);
  session.turns.push({ tasks:[{ id:'next-task' }] });
  assert.equal(currentTestDesign(session), undefined);
  assert.deepEqual(currentArtifacts(null), []);
});

test('workspace allows discussion without a repository, but never a partial version scope', () => {
  assert.equal(contextReady({ repository: null }), true);
  assert.equal(contextReady({ repository: { repositoryKey:'orders', branch:'main', commitId:'' } }), false);
  assert.equal(contextReady({ repository: { repositoryKey:'orders', branch:'main', commitId:'a'.repeat(40) } }), true);
});
test('changing only serial/parallel grouping is still a reviewable flow change', () => {
  const call = { id:'login', label:'登录', operationRef:'login@1' };
  const baseline = { nodes:[call], testPoints:[], steps:[{ id:'s1', mode:'SERIAL', calls:[call] }] };
  const after = structuredClone(baseline); after.steps[0].mode = 'PARALLEL';
  assert.ok(flowChanges({ baseline, draft:{ flow:after } }).some(c => c.includes('执行模式')));
  assert.ok(!flowChanges({ baseline, draft:{ flow:after } }).some(c => c.includes('保持不变')));
});
test('deleted calls and changed assertions remain explicit instead of silently accepted', () => {
  const baseline = { nodes:[{ id:'pay', label:'支付', operationRef:'pay@1' }], testPoints:[{ id:'normal', assertions:{ pay:['expected'] } }], steps:[] };
  const changes = flowChanges({ baseline, draft:{ flow:{ nodes:[], testPoints:[], steps:[] } } });
  assert.ok(changes.some(c => c.startsWith('删除：支付')));
  assert.ok(changes.some(c => c.includes('断言')));
});
test('run evidence links keep the stable child run identity', () => {
  assert.equal(taskLink({ plan:{ action:'RUN_SCENARIO' }, childId:'run/one' }), '/business-testing/runs?runId=run%2Fone');
  assert.equal(taskLink({ plan:{ action:'RUN_SCENARIO' } }), null);
  assert.equal(taskLink({ plan:{ action:'ANALYZE_REPOSITORY' }, childId:'repo-task' }), '/background/tasks?task=repo-task');
  assert.equal(taskLink({ plan:{ action:'FILL_FLOW' }, childId:'fill-task' }), '/business-testing/tasks?fillTask=fill-task');
});

test('code review task links to its durable review report',()=>{
  assert.equal(taskLink({plan:{action:'REVIEW_CODE'},childId:'rev_123'}),'/review?session=rev_123');
});


test('workbench shows observation only for tasks that evaluate actual runs', () => {
  const turn = actions => ({ tasks: actions.map(action => ({ plan: { action } })) });
  assert.deepEqual(workspacePhases(turn(['GENERATE_API_DOCS','DESIGN_CASES','CHECK_FLOW'])), ['PLANNING','EXECUTING','VALIDATING','COMPLETED']);
  assert.deepEqual(workspacePhases(turn(['RUN_SCENARIO','OBSERVE_RUN','DIAGNOSE_RUN'])), ['PLANNING','EXECUTING','OBSERVING','REVIEWING','COMPLETED']);
  assert.deepEqual(workspacePhases(turn(['REVIEW_CODE'])), ['PLANNING','REVIEWING','COMPLETED']);
});
