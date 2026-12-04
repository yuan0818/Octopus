import test from 'node:test';
import assert from 'node:assert/strict';
import { readAgentEntry, repositoryAgentPath } from '../src/pages/AgentWorkspace/entryModel.ts';
import { builtinTaskRequirement } from '../src/pages/AgentWorkspace/builtinTasks.ts';

test('repository delegation roundtrips exact version and module while discarding console filters and private values', () => {
  const scope = { repository: 'repo:支付/platform', branch: 'release/订单 & v2', commit: 'a'.repeat(40), module: '订单/api & 回调' };
  const url = new URL(repositoryAgentPath('ANALYZE_REPOSITORY', new URLSearchParams({ ...scope, page: '3', task: 'old-task', password: 'private', environment: 'production' }).toString()), 'http://localhost');
  assert.equal(url.pathname, '/agent');
  assert.deepEqual(Object.fromEntries(url.searchParams), { task: 'ANALYZE_REPOSITORY', ...scope });
  const entry = readAgentEntry(url.search);
  assert.equal(entry.task, 'ANALYZE_REPOSITORY');
  assert.deepEqual(entry.context, { repository: { repositoryKey: scope.repository, branch: scope.branch, commitId: scope.commit, modulePaths: [scope.module] }, environment: 'test' });
  assert.ok(entry.goal.includes(scope.module));
  assert.ok(entry.goal.includes('全部模块'));
  assert.equal(builtinTaskRequirement(entry.task, entry.context, false), '');
});

test('analysis entry without a complete repository still requires context before sending', () => {
  for (const search of ['', 'repository=r', 'repository=r&branch=main&commit=abc']) {
    const entry = readAgentEntry(new URL(repositoryAgentPath('ANALYZE_REPOSITORY', search), 'http://localhost').search);
    assert.ok(builtinTaskRequirement(entry.task, entry.context, false));
  }
  assert.equal(readAgentEntry('?task=ANALYZE_REPOSITORY&module=orphan&branch=main').context.repository, null);
});

test('query delegation prepares questions against adopted knowledge instead of starting a new analysis', () => {
  const entry = readAgentEntry('?task=QUERY_REPOSITORY&repository=r&branch=main&commit=' + 'b'.repeat(40));
  assert.equal(entry.task, 'QUERY_REPOSITORY');
  assert.ok(entry.goal.includes('已采用'));
  assert.equal(builtinTaskRequirement(entry.task, entry.context, false), '');
});

test('existing sessions ignore incoming task/context and prompt handoffs', () => {
  const entry = readAgentEntry('?task=ANALYZE_REPOSITORY&repository=other', { goal: 'replace history' }, 'saved-session');
  assert.deepEqual(entry, { context: { repository: null, environment: 'test' }, goal: '', task: null });
});

test('plain new sessions stay empty and older state-based goal handoffs still work', () => {
  assert.equal(readAgentEntry().goal, '');
  assert.equal(readAgentEntry().task, null);
  assert.equal(readAgentEntry('', { goal: '继续分析已有运行' }).goal, '继续分析已有运行');
  assert.equal(readAgentEntry('', { goal: 123 }).goal, '');
  for (const task of ['invalid task', '../shell']) {
    const entry = readAgentEntry(`?task=${task}&repository=other`);
    assert.equal(entry.task, null);
    assert.equal(entry.context.repository, null);
  }
});


test('obsolete custom skill links open a plain draft without selecting an implementation', () => {
  const entry=readAgentEntry('?task=contract-evolution&repository=other');
  assert.equal(entry.task,null);
  assert.equal(entry.context.repository,null);
  assert.equal(readAgentEntry('?task=EVOLVE_FLOW').task,'GENERATE_CASES');
});


test('legacy flow links retain their purpose and version in the unified entry', () => {
  for (const [id, phrase] of [['CREATE_FLOW','规划'],['EVOLVE_FLOW','更新'],['FILL_FLOW','补齐']]) {
    const entry=readAgentEntry(`?task=${id}&flowId=flow&flowRevision=2`);
    assert.equal(entry.task,'GENERATE_CASES');assert.ok(entry.goal.includes(phrase));
    assert.equal(entry.context.flowId,'flow');assert.equal(entry.context.flowRevision,2);
  }
});
