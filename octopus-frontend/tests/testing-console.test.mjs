import test from 'node:test';
import assert from 'node:assert/strict';
import { testingSections, testingConsolePath, resolveTestingView } from '../src/pages/BusinessTesting/consoleModel.ts';
import { businessTestingPath } from '../src/pages/BusinessTesting/navigationModel.ts';
import { readAgentEntry, agentTaskPath } from '../src/pages/AgentWorkspace/entryModel.ts';
import { builtinTaskRequirement } from '../src/pages/AgentWorkspace/builtinTasks.ts';

test('console groups formerly independent concepts under five user-facing destinations', () => {
  assert.deepEqual(testingSections.map(s=>s.title), ['测试用例','测试结果','接口目录','环境与变量','函数与工具']);
  for (const view of ['flows','scenarios','tasks','dsl','runs','regressions','operations','context','extensions']) {
    const url=new URL(testingConsolePath(view,'flowId=flow&flowRevision=2&fillTask=child&runId=run&id=batch&password=secret'),'http://localhost');
    assert.equal(resolveTestingView(url.pathname.split('/').at(-1),url.search),view);
    assert.equal(url.searchParams.get('fillTask'),'child');assert.equal(url.searchParams.get('id'),'batch');assert.equal(url.searchParams.has('password'),false);
  }
});
test('switching views removes old tab state and preserves stable artifact identity', () => {
  const path=businessTestingPath('flows','view=suggestions&flowId=flow&flowRevision=2&caseTaskId=candidate');
  assert.equal(path,'/business-testing/cases?flowId=flow&flowRevision=2&caseTaskId=candidate');
  assert.equal(resolveTestingView('results','?view=batches'),'regressions');
  assert.equal(resolveTestingView('cases','?view=unknown'),null);
});
test('legacy impact hands off exact versions and requires context before regression', () => {
  const path=businessTestingPath('impact','repository=orders&branch=main&baseCommit='+ 'a'.repeat(40)+'&targetCommit='+ 'b'.repeat(40)+'&password=secret');
  const entry=readAgentEntry(new URL(path,'http://localhost').search);
  assert.equal(entry.task,'REGRESSION');assert.equal(entry.context.baseCommitId,'a'.repeat(40));assert.equal(entry.context.repository.commitId,'b'.repeat(40));
  assert.equal(builtinTaskRequirement(entry.task,entry.context,false),'');
  assert.ok(builtinTaskRequirement(entry.task,{...entry.context,baseCommitId:null},false));
});
test('artifact delegation prepares the selected action and unsaved draft without a server session', () => {
  const draft={flowId:'draft',revision:0,nodes:[{id:'call'}]};
  const entry=readAgentEntry('',{context:{repository:null,environment:'test'},draft,task:'FILL_FLOW',goal:'补齐参数'});
  assert.equal(entry.task,'GENERATE_CASES');assert.deepEqual(entry.draft,draft);assert.equal(entry.goal,'补齐参数');
  const run=readAgentEntry(new URL(agentTaskPath('RUN_SCENARIO','scenarioId=stable&flowId=flow&flowRevision=2'),'http://localhost').search);
  assert.equal(run.context.scenarioId,'stable');assert.equal(run.context.flowRevision,2);
  assert.equal(builtinTaskRequirement(run.task,run.context,false),'');
});
