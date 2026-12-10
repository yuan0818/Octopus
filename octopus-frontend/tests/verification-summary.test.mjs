import test from 'node:test';
import assert from 'node:assert/strict';
import { verificationSummary, verificationResultLabel, differenceLabel, expectedPresent, checkValue, observationLabel } from '../src/pages/BusinessTesting/verificationSummaryModel.ts';

test('an old timeout does not imply retries and explicit retries show their bounds', () => {
  assert.match(observationLabel({timeoutMillis:5000}), /单轮/);
  assert.match(observationLabel({timeoutMillis:5000,retry:null}), /单轮/);
  assert.match(observationLabel({timeoutMillis:5000,retry:{maxAttempts:3,intervalMillis:250,reason:'异步刷新'}}), /3 轮.*250 毫秒.*5 秒.*异步刷新/);
  assert.match(observationLabel({kind:'KAFKA',timeoutMillis:5000}), /新消息/);
});

test('legacy field checks are readable and do not claim full response coverage', () => {
  const summary = verificationSummary({ kind: 'DATASTORE_VERIFY', expected: { kind: 'SQL', expect: { path: '$.rows[0].branch', operator: 'EQ', value: { source: 'response', value: 'branchFromApi' } } } });
  assert.equal(summary.title, '接口与数据库字段一致');
  assert.match(summary.expectation, /branch/);
  assert.equal(summary.scope, '仅核对所配置字段。');
  assert.ok(!JSON.stringify(summary).includes('branchFromApi'));
});
test('TTL and COUNT are described without conflating existence and consistency', () => {
  const count = verificationSummary({ kind: 'DATASTORE_VERIFY', expected: { kind: 'SQL', sql: { count: true }, expect: { path: '$.rows[0].count', operator: 'EQ', value: { source: 'literal', value: 0 } } } });
  assert.equal(count.expectation, '匹配记录数应等于 0。');
  assert.match(count.scope, /不代表/);
  const ttl = verificationSummary({ kind: 'DATASTORE_VERIFY', expected: { kind: 'REDIS', redis: { command: 'TTL' }, expect: { path: '$.value', operator: 'GT', value: { source: 'literal', value: 0 } } } });
  assert.equal(ttl.title, '缓存有效期');
  assert.match(ttl.expectation, /大于 0 秒/);
  assert.match(ttl.scope, /-1/);
});
test('full response summary includes both data sources and explicit array/time rules', () => {
  const summary = verificationSummary({ kind: 'DATASTORE_RESPONSE', expected: { reads: [{kind:'SQL'}, {kind:'REDIS'}], arrays:[{path:'$.items',keys:['id'],ordered:false}], times:[{path:'$.time',kind:'local_datetime'}] } });
  assert.equal(summary.title, '接口与数据库、缓存完整内容一致');
  assert.match(summary.scope, /遗漏与多出/);
  assert.match(summary.rules[0], /允许顺序不同/);
  assert.match(summary.rules[1], /本地日期时间/);
  assert.equal(verificationSummary({kind:'DATASTORE_VERIFY',expected:null}).title, '数据检查待完善');
});
test('reports preserve null versus missing and cannot present infrastructure errors as pass or defect', () => {
  assert.equal(verificationResultLabel('ERROR'), '无法判定');
  assert.equal(verificationResultLabel('FAIL'), '失败');
  assert.equal(expectedPresent({detail:'EXTRA_FIELD · expectedPresent=false · actualPresent=true'}), false);
  assert.equal(expectedPresent({expectedPresent:true,detail:'expectedPresent=false'}), true);
  assert.notEqual(checkValue(null), checkValue(null, false));
  assert.match(checkValue(null,true,'RUN_BUDGET_EXCEEDED'), /采集受限/);
  assert.equal(differenceLabel('DUPLICATE_IDENTITY · expectedPresent=true'), '列表身份重复');
});
test('null omission compatibility is explicit and retains its field and justification', () => {
  const plan = {reads:[{kind:'REDIS'}],arrays:[],times:[]};
  assert.deepEqual(verificationSummary({kind:'DATASTORE_RESPONSE',expected:plan}).rules, []);
  const summary = verificationSummary({kind:'DATASTORE_RESPONSE',expected:{...plan,nullEquivalences:[{path:'$.data.note',reason:'契约允许省略空备注'}]}});
  assert.deepEqual(summary.rules, ['$.data.note：允许字段缺失与 null 等价；依据：契约允许省略空备注']);
});
