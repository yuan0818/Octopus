import test from 'node:test';
import assert from 'node:assert/strict';
import { assertionTargetPath, assertionEditorPath, assertionTargetIssue } from '../src/pages/BusinessTesting/assertionModel.ts';

test('legacy field references display the exact comparison property', () => {
  const check = { kind: 'JSON_CONTAINS_CONTEXT', path: '$.data', expected: { key: 'wanted', type: 'string', field: 'state' } };
  assert.equal(assertionTargetPath(check), '$.data[*].state');
  assert.equal(assertionTargetIssue(check), undefined);
  assert.equal(assertionTargetPath({ kind: 'JSON_CONTAINS', path: '$.tags', expected: 'blue' }), '$.tags[*]');
});

test('typing a new membership path does not insert a wildcard into unfinished input', () => {
  for (const path of ['$', '$.', '$.items', '$.items[', '$.items[*].code'])
    assert.equal(assertionEditorPath({ kind: 'JSON_CONTAINS', path, expected: 'ok' }), path);
});

test('nested property membership is allowed without guessing indexes', () => {
  const check = { kind: 'JSON_CONTAINS', path: '$.groups[*].members[*].role', expected: 'owner' };
  assert.equal(assertionTargetPath(check), check.path);
  assert.equal(assertionTargetIssue(check), undefined);
  assert.ok(assertionTargetIssue({ ...check, kind: 'JSON_EQUALS' }));
  assert.ok(assertionTargetIssue({ ...check, expected: { role: 'owner' } }));
  assert.ok(assertionTargetIssue({ ...check, path: '$..role' }));
  assert.ok(assertionTargetIssue({ ...check, path: '$.items[*]ignored.role' }));
});
