import test from 'node:test';
import assert from 'node:assert/strict';
import { decisionCounts, decisionRequest, findingDecision, findingReferences, readReviewReport } from '../src/pages/Review/reviewModel.ts';

const finding = { id: 42, sessionId: 'report-A', decisionVersion: 3, findingText: '重复扣款', passed: false };
test('legacy findings stay pending without changing original verdicts', () => {
  assert.equal(findingDecision(finding), 'PENDING');
  assert.deepEqual(decisionCounts([finding, { ...finding, decision: 'ACCEPTED' }, { ...finding, decision: 'REJECTED' }]), { PENDING: 1, ACCEPTED: 1, REJECTED: 1 });
  assert.equal(finding.passed, false);
});
test('decisions bind to a persistent finding and its expected version', () => {
  assert.deepEqual(decisionRequest(finding, 'ACCEPTED'), { sessionId: 'report-A', findingId: 42, decision: 'ACCEPTED', reason: '', expectedVersion: 3 });
  assert.equal(decisionRequest(finding, 'PENDING', 'old reason').reason, '');
  assert.equal(finding.decision, undefined);
});
test('rejection needs a meaningful reason and validates note length', () => {
  assert.throws(() => decisionRequest(finding, 'REJECTED', '  '), /拒绝原因/);
  assert.throws(() => decisionRequest(finding, 'REJECTED', 'x'.repeat(2001)), /2000/);
  assert.throws(() => decisionRequest(finding, 'FIXED'), /无效/);
  assert.equal(decisionRequest(finding, 'REJECTED', ' 已有幂等保护 ').reason, '已有幂等保护');
});
test('references handle stored JSON and older plain text safely', () => {
  assert.deepEqual(findingReferences('["Order#pay:42",123]'), ['Order#pay:42']);
  assert.deepEqual(findingReferences('Order#pay:42'), ['Order#pay:42']);
  assert.deepEqual(findingReferences(null), []);
});
test('historical report parsing tolerates missing and malformed payloads', () => {
  assert.equal(readReviewReport({ fullReport: '{invalid' }), null);
  assert.equal(readReviewReport({}), null);
  const report = { summary: { highestSeverity: 'HIGH' }, issues: [] };
  assert.deepEqual(readReviewReport({ fullReport: JSON.stringify(report) }), report);
});
