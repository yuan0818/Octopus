import test from 'node:test';
import assert from 'node:assert/strict';
import { verificationValues, expectationOperators, redisCommand, expectationLabels } from '../src/pages/BusinessTesting/verificationModel.ts';

const cache = { kind: 'REDIS', sql: null, kafka: null, redis: { command: 'HGET', keyPrefix: 'order:', key: { source: 'context', value: 'order.id' }, field: 'status' }, expect: { path: '$.value.status', operator: 'EQ', value: { source: 'literal', value: 'PAID' } } };

test('Redis command changes clear incompatible paths, hash fields and expectations', () => {
  const ttl = { ...cache, ...redisCommand(cache, 'TTL') };
  assert.equal(ttl.redis.field, null);
  assert.deepEqual(ttl.expect, { path: '$.value', operator: 'GT', value: { source: 'literal', value: 0 } });
  assert.ok(!expectationOperators(ttl).includes('EXISTS'));
  const existence = { ...ttl, ...redisCommand(ttl, 'EXISTS') };
  assert.deepEqual(existence.expect, { path: '$.value', operator: 'EQ', value: { source: 'literal', value: true } });
  assert.deepEqual(expectationOperators(existence), ['EQ', 'NE']);
});

test('SQL null filters do not create fake variable bindings', () => {
  const plan = { kind: 'SQL', sql: { count: false, where: [{ column: 'deleted_at', operator: 'IS_NULL', value: null }, { column: 'id', operator: 'EQ', value: { source: 'context', value: 'id' } }] }, redis: null, kafka: null, expect: { path: '$.rows[0].status', operator: 'IS_NULL', value: null } };
  assert.deepEqual(verificationValues(plan), [{ source: 'context', value: 'id' }]);
  assert.ok(expectationOperators(plan).includes('IS_NULL'));
  assert.ok(!expectationOperators({ ...plan, sql: { ...plan.sql, count: true } }).includes('EXISTS'));
  assert.notEqual(expectationLabels.IS_NULL, expectationLabels.NOT_EXISTS);
});

test('response comparisons preserve current response binding and only permit equality', () => {
  const plan = { ...cache, expect: { path: '$.value.status', operator: 'EQ', value: { source: 'response', value: 'api.status' } } };
  assert.deepEqual(expectationOperators(plan), ['EQ']);
  assert.ok(verificationValues(plan).some(v => v.source === 'response' && v.value === 'api.status'));
});
