import test from 'node:test';
import assert from 'node:assert/strict';
import { planningRequest, planningReply, planningFileError, planningScopeReady } from '../src/pages/BusinessTesting/planningChatModel.ts';

test('repository planning pins the code version and discovers APIs without manual selection', () => {
  const scope = { repositoryKey:'repo:orders', branch:'main', commitId:'a'.repeat(40), modulePaths:['orders'] };
  const result = planningRequest('下单后确认库存扣减', ['unrelated@v1'], [], [], undefined, scope);
  assert.deepEqual(result.scope, scope);
  assert.deepEqual(result.operationRefs, []);
  scope.modulePaths.push('payments');
  assert.deepEqual(result.scope.modulePaths, ['orders']);
});
test('partial repository selection cannot accidentally fall back to unscoped planning', () => {
  const scope = { repositoryKey:'repo:orders', branch:'main', commitId:'' };
  assert.equal(planningScopeReady(scope), false);
  assert.throws(() => planningRequest('下单', [], [], [], undefined, scope), /已分析提交/);
  const unselected = { repositoryKey:'', branch:'', commitId:'' };
  assert.equal(planningScopeReady(unselected), true);
  assert.equal(planningRequest('讨论需求', [], [], [], undefined, unselected).scope, undefined);
});

test('follow-up planning includes conversation, document bodies and the previous draft', () => {
  const history = [{ id:'1', role:'user', content:'先登录再下单' }, { id:'2', role:'assistant', content:'订单查询是否可以并行？' }];
  const documents = [{ id:'local', name:'需求.md', size:32, content:'订单和支付查询不能并行' }];
  const plan = { name:'下单', steps:[], assumptions:[], questions:['查询顺序？'] };
  const result = planningRequest(' 保持串行 ', ['login@v1'], history, documents, plan);
  assert.equal(result.goal,'保持串行');
  assert.deepEqual(result.history, history.map(({role,content}) => ({role,content})));
  assert.deepEqual(result.documents, [{ name:'需求.md', size:32, content:'订单和支付查询不能并行' }]);
  assert.equal(result.previousPlan, plan);
  assert.deepEqual(result.operationRefs,['login@v1']);
  assert.equal(documents[0].id,'local');
});
test('file-only requests are meaningful and removed attachments are not resent', () => {
  assert.match(planningRequest('', [], [], [{name:'目标.txt',size:1,content:'目标'}]).goal,/上传的文件/);
  const next = planningRequest('继续',[],[],[]);
  assert.deepEqual(next.documents,[]); assert.equal(next.previousPlan,undefined);
});
test('long conversations keep the latest exchanges within server limits', () => {
  const messages = Array.from({length:40},(_,i)=>({id:String(i),role:i%2?'assistant':'user',content:String(i).padEnd(6000,'x')}));
  const result = planningRequest('继续',[],messages,[]);
  assert.equal(result.history.length,8);
  assert.equal(result.history.at(-1).content,messages.at(-1).content);
  assert.equal(messages.length,40);
});
test('chat shows real assistant replies with a bounded legacy response fallback', () => {
  assert.equal(planningReply({plan:{reply:'请补充登录接口'}}),'请补充登录接口');
  assert.match(planningReply({plan:{name:'查询',steps:[{}],questions:[]}}),/1 个步骤/);
});
test('upload validation handles supported documents, empty files, binary formats and size limits', () => {
  for (const name of ['需求.PDF','需求.docx','api.json','需求.md']) assert.equal(planningFileError({name,size:20}),null);
  assert.match(planningFileError({name:'photo.png',size:20}),/格式/);
  assert.match(planningFileError({name:'empty.txt',size:0}),/为空/);
  assert.match(planningFileError({name:'large.pdf',size:5*1024*1024+1}),/5 MB/);
});
