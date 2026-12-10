#!/usr/bin/env python3
"""Independently score frozen platform evidence; never rewrite model assertions."""
import argparse
import json
from pathlib import Path


def audit(path):
    def read(name):
        return json.loads((path / (name + '.json')).read_text())
    linked = read('01-linked-intent')
    conflict = read('04-requirement-conflict-intent')
    unlinked = read('05-unlinked-intent')
    baseline = read('01-baseline-report')
    reports = [read(n + '-report') for n in ('01-baseline', '02-envelope-defect', '03-id-defect', '04-new-requirement-vs-implementation', '05-unlinked-execution')]
    planned = {b['clauseRef']: b for b in conflict['requirementChecks'] if b['clauseRef'].endswith(':ENVELOPE')}
    expected_conflict = any(c['kind'] == 'JSON_EQUALS' and c['path'] in {'$.message', '$.body.message'} and json.loads(c['expectedJson']) == 'accepted'
        and any(b['callId'] == call['id'] and c['id'] in b['checkIds'] and b['implementationConflict'] for b in planned.values())
        for call in conflict['calls'] for c in call['checks'])
    queries = [a for s in baseline['samples'] for a in (s.get('datastore') or {}).get('attempts', [])]
    checks = {
        'server_froze_two_linked_clauses': len(linked['requirementSnapshot']['clauses']) == 2,
        'all_five_runs_match_expected': [r['verdict'] for r in reports] == ['PASS', 'FAIL', 'FAIL', 'FAIL', 'PASS'],
        'all_five_requirement_outcomes_match': [r['requirements']['state'] for r in reports] == ['PASS', 'FAIL', 'FAIL', 'FAIL', 'NOT_LINKED'],
        'baseline_has_actual_clause_evidence': all(c['state'] == 'PASS' and all(k['observations'] for k in c['checks']) for c in baseline['requirements']['clauses']),
        'real_database_queries_and_results_recorded': len(queries) == 2 and all(json.loads(a['query']['body'])['kind'] == 'SQL' and a['status'] == 'RETURNED' and a['resultPresent'] and all(a[k]['captureStatus'] == 'CAPTURED' and not a[k]['truncated'] for k in ('query', 'result')) for a in queries),
        'faults_locate_exact_clauses': [{c['clause']['clauseId']:c['state'] for c in r['requirements']['clauses']} for r in reports[1:3]] == [{'ENVELOPE':'FAIL','TASK_ID':'PASS'}, {'ENVELOPE':'PASS','TASK_ID':'FAIL'}],
        'requirement_wins_over_implementation': expected_conflict,
        'new_requirement_revision_frozen': all(c['revision'] == 2 for c in conflict['requirementSnapshot']['clauses']),
        'changed_requirement_requires_review': bool(read('revision-impact')) and all(c['needsReview'] for c in read('revision-impact')),
        'unlinked_generation_and_execution_continue': not unlinked['requirementChecks'] and unlinked['requirementSnapshot']['state'] == 'NOT_LINKED' and reports[-1]['executionComplete'],
        'historical_report_unchanged': read('summary')['checks']['historical_report_unchanged'],
        'business_data_unchanged': read('summary')['checks']['business_data_unchanged'],
        'llm_recommends_target_api': read('summary')['checks']['llm_recommends_target_api'],
    }
    result = {'verdict': 'PASS' if all(checks.values()) else 'FAIL', 'checks': checks, 'runs': read('summary')['runs'], 'sessions': read('summary')['sessions'], 'source': 'frozen real LLM platform generation and JMeter evidence'}
    (path / 'audit.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return result


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__); p.add_argument('path', type=Path); args = p.parse_args()
    assert audit(args.path)['verdict'] == 'PASS'
