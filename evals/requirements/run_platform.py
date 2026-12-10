#!/usr/bin/env python3
"""Real-model requirements -> API -> generated assertions -> JMeter evidence.

Uses the isolated Octopus datastore-validation fixture. Only the fixture's API/cache
responses are faulted. Business rows and generated oracles are never changed.
All evidence stays under --out; fresh Agent sessions perform every generation.
"""
import argparse
import copy
import json
import time
import urllib.request
import uuid
from pathlib import Path

BASE = 'http://127.0.0.1:8086/api/business-testing'
CACHE = 'http://127.0.0.1:18088'
UPSTREAM = 'http://127.0.0.1:8080/api/analysis/tasks/5'


def api(url, body=None):
    request = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(), headers={'Content-Type': 'application/json'})
    with urllib.request.urlopen(request, timeout=300) as response:
        value = json.load(response)
    if isinstance(value, dict) and 'success' in value and 'data' in value:
        if not value['success']:
            raise RuntimeError(str(value.get('message')))
        return value['data']
    return value


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--out', type=Path, required=True)
    p.add_argument('--source-session', default='e553aee4-f57f-4fb5-93fa-31f234e81d25')
    p.add_argument('--model', default='deepseek-flash')
    p.add_argument('--resume-after-baseline', action='store_true', help='Resume saved conflict/unlinked work after three completed baseline/fault runs')
    args = p.parse_args(); args.out.mkdir(parents=True, exist_ok=True)
    uid = uuid.uuid4().hex[:8]
    summary = json.loads((args.out / 'summary.json').read_text()) if args.resume_after_baseline else {'model': args.model, 'checks': {}, 'sessions': [], 'runs': []}

    def save(name, obj):
        (args.out / (name + '.json')).write_text(json.dumps(obj, ensure_ascii=False, indent=2) + '\n')

    def event(**obj):
        print(json.dumps(obj, ensure_ascii=False), flush=True); save('summary', summary)

    source = api(BASE + '/agent/sessions/' + args.source_session)
    context = copy.deepcopy(source['context'])
    for key in ('flowId', 'flowRevision', 'scenarioId', 'runId', 'testPointId', 'baseCommitId', 'reviewTarget'):
        context[key] = None
    context.update(model=args.model, environment='datastore-validation')
    scope = context['repository']
    scope.update(branch='self-validation', commitId='7eda852fd72e38fb60bf6db695158ff5100396de')
    endpoint = api('http://127.0.0.1:8080/api/query/endpoints?branch=self-validation&commitId=' + scope['commitId'])
    endpoint = next(e for e in endpoint if e['projectId'] == 8 and e['httpMethod'] == 'GET' and e['path'] == '/api/analysis/tasks/{taskId}')
    root = next(r for r in api('http://127.0.0.1:8080/api/query/repository-scopes') if r['key'] == scope['repositoryKey'])
    detail = api(BASE + '/catalog/detail', {'endpoint': endpoint, 'project': root['name'], 'module': 'code-intelligence'})
    operation = detail['operation']['operationId'] + '@' + detail['operation']['revision']
    req = None
    original = json.loads((args.out / 'business-before.json').read_text()) if args.resume_after_baseline else api(UPSTREAM)
    save('business-before', original)
    assert api(CACHE + '/__evaluation/state')['testOnly']
    goal = ('只生成 1 个独立可执行用例，验证 GET /api/analysis/tasks/{taskId}，使用现有环境上下文 analysisTaskId=5 的已完成测试任务。'
            '不创建任务、不写业务数据库，不调用其他 API。请从所选版本源码取证，自动读取该 API 已关联的需求条款作为业务预期，'
            '逐条关联到真实断言；若无需求关联，正常完成用例生成，不等待用户。不要将临时评测内容写入项目长期记忆。'
            '存储验证按真实源码依赖规划，数据库连接使用已配置的 business_mysql；查询条件独立来自请求或环境上下文，'
            '先读取 DDL，再批量查询完整响应所需数据；不要把实现中的 SQL 复制为验证查询。正常任务包含步骤列表，数据库需要检查完整内容；缓存仅在源码确有依赖时纳入。'
            '只完成草稿，后续由评测脚本采用并执行。')

    def generate(label):
        previous = next((x for x in summary['sessions'] if x['label'] == label), None) if args.resume_after_baseline else None
        if previous:
            url = BASE + '/agent/sessions/' + previous['id']; session = api(url)
            save(label + '-before-resume-' + str(session['revision']), session)
            if session['turns'][-1]['state'] in {'FAILED', 'PAUSED', 'NEEDS_INPUT', 'WAITING_REVIEW'}:
                session = api(url + '/commands/resume', {'revision': session['revision']})
            event(phase='resuming', label=label, sessionId=session['id'])
        else:
            session = api(BASE + '/agent/sessions', {'id': str(uuid.uuid4()), 'title': '需求追溯评测：' + label + ' · ' + uid, 'context': context})
            summary['sessions'].append({'id': session['id'], 'label': label}); event(phase='generating', label=label, sessionId=session['id'])
            url = BASE + '/agent/sessions/' + session['id']
            session = api(url + '/messages', {'requestId': 'req_eval_' + uuid.uuid4().hex, 'revision': session['revision'], 'content': goal, 'context': context, 'documents': [], 'builtinTask': 'GENERATE_CASES'})
        started = time.monotonic(); last = ''
        while session['turns'][-1]['state'] in {'QUEUED', 'RUNNING'}:
            if time.monotonic() - started > 1200:
                save(label + '-generation', session); raise TimeoutError(label)
            state = [(t['plan']['action'], t['state']) for t in session['turns'][-1]['tasks']]
            if str(state) != last:
                event(phase=label, tasks=state); last = str(state)
            time.sleep(3); session = api(url)
        save(label + '-generation', session)
        assert session['turns'][-1]['state'] in {'READY', 'COMPLETED'}, session['turns'][-1].get('error')
        assert len(session['drafts']) == 1, 'Expected one unmodified generated draft'
        flow_id = session['drafts'][0]['flow']['flowId']
        session = api(url + '/apply', {'revision': session['revision'], 'taskId': flow_id}); save(label + '-adopted', session)
        draft = session['applied']; flow = draft['definition']; point = flow['testPoints'][0]
        intent = point['generatedFrom']['design']['intent']; save(label + '-intent', intent)
        assert len(flow['testPoints']) == 1
        confirmed = api(BASE + f"/flows/{flow_id}/{flow['revision']}/decision", {'expectedHash': draft['hash'], 'accept': True}); save(label + '-confirmed', confirmed)
        scenario = api(BASE + '/scenarios', {'flowId': flow_id, 'flowRevision': confirmed['definition']['revision'], 'testPointId': point['id'], 'changeEvidenceRefs': []})
        save(label + '-scenario', scenario)
        defaults = api(BASE + '/contexts/execution-defaults', {'scenarioId': scenario['id'], 'environment': 'datastore-validation'})
        assert not defaults['warnings'], defaults['warnings']
        profile = dict(services=defaults['services'], initialContext=defaults['initialContext'], secretEnvironmentNames={}, environment='datastore-validation')
        return scenario, profile, intent

    def run(label, scenario, profile, fault, expected, req_expected):
        api(CACHE + '/__evaluation/control', {'fault': fault})
        ir = api(BASE + '/scenarios/' + scenario['id'] + '/ir')
        result = api(BASE + '/scenarios/' + scenario['id'] + '/runs', {'profile': profile, 'timeoutSeconds': 90})
        started = time.monotonic()
        while result['state'] in {'QUEUED', 'RUNNING'}:
            assert time.monotonic() - started < 150, 'Run timeout'
            time.sleep(1); result = api(BASE + '/runs/' + result['id'])
        save(label + '-run', result)
        report = json.loads(result['reportJson']); save(label + '-report', report)
        trace = report.get('requirements'); save(label + '-trace', trace)
        summary['runs'].append({'label': label, 'id': result['id'], 'verdict': result['verdict'], 'requirements': trace['state'], 'clauses': [{'id': r['clause']['clauseId'], 'state': r['state']} for r in trace['clauses']]})
        event(phase='executed', **summary['runs'][-1])
        assert result['verdict'] == expected, result.get('error')
        assert trace['state'] == req_expected, trace
        assert report['executionComplete']
        assert api(BASE + '/scenarios/' + scenario['id'] + '/ir') == ir, 'Frozen oracle changed'
        assert api(UPSTREAM) == original, 'Business data changed'
        return result, trace

    def edit(v, **changes):
        body = {k: v[k] for k in ('id', 'repositoryKey', 'title', 'sourceType', 'sourceKey', 'sourceUrl', 'originalText', 'state', 'clauses', 'links')}
        body['expectedRevision'] = v['revision']; body.update(changes)
        return api(BASE + '/requirements', body)

    try:
        if args.resume_after_baseline:
            assert len(summary['runs']) >= 3
            req = api(BASE + '/requirements/' + summary['requirementId'])
        else:
            clauses = [{'id': 'ENVELOPE', 'text': 'GET /api/analysis/tasks/{taskId} 查询已存在任务成功时，HTTP 200，响应 success 为布尔 true，message 必须等于字符串 success。'},
                       {'id': 'TASK_ID', 'text': '查询任务返回 data.id 必须为数值且等于本次请求的 taskId；本次固定只读评测数据 taskId=5。'}]
            req = api(BASE + '/requirements', {'repositoryKey': scope['repositoryKey'], 'title': '评测专用：任务查询验收 · ' + uid, 'sourceType': 'MANUAL', 'sourceKey': 'evaluation-' + uid, 'sourceUrl': '', 'originalText': '\n'.join(c['text'] for c in clauses), 'state': 'ACTIVE', 'clauses': clauses, 'links': [{'scope': scope, 'operationRef': operation, 'clauseIds': ['ENVELOPE', 'TASK_ID'], 'state': 'CONFIRMED', 'reason': '隔离评测指定 API；只读测试数据'}]})
            save('requirement-v1', req); summary['requirementId'] = req['id']; event(phase='requirement-created', id=req['id'])
            recommendations = api(BASE + '/requirements/' + req['id'] + '/recommend', {'scope': scope, 'model': args.model})
            save('llm-association-recommendations', recommendations)
            summary['checks']['llm_recommends_target_api'] = any(m['operationRef'] == operation and set(m['clauseIds']) == {'ENVELOPE', 'TASK_ID'} for m in recommendations['matches'])
            normal, profile, intent = generate('01-linked')
            summary['checks']['linked_clauses_frozen'] = len(intent['requirementSnapshot']['clauses']) == 2 and bool(intent['requirementChecks'])
            result, trace = run('01-baseline', normal, profile, 'REFERENCE', 'PASS', 'PASS')
            baseline_report = result['reportJson']; baseline_id = result['id']
            summary['checks']['actual_assertions_prove_all_clauses'] = all(c['state'] == 'PASS' and all(k['observations'] for k in c['checks']) for c in trace['clauses'])
            _, failed = run('02-envelope-defect', normal, profile, 'BOTH_MESSAGE', 'FAIL', 'FAIL')
            summary['checks']['envelope_defect_detected'] = any(c['clause']['clauseId'] == 'ENVELOPE' and c['state'] == 'FAIL' for c in failed['clauses'])
            _, failed = run('03-id-defect', normal, profile, 'BOTH_ID', 'FAIL', 'FAIL')
            summary['checks']['id_defect_detected'] = any(c['clause']['clauseId'] == 'TASK_ID' and c['state'] == 'FAIL' for c in failed['clauses'])
            clauses2 = copy.deepcopy(clauses); clauses2[0]['text'] = clauses2[0]['text'].replace('字符串 success', '字符串 accepted（这是新业务要求，即使当前源码返回 success，也必须保留 accepted 预期并报告冲突）')
            req = edit(req, originalText='\n'.join(c['text'] for c in clauses2), clauses=clauses2); save('requirement-v2', req)
            impact = api(BASE + '/requirements/' + req['id'] + '/impact'); save('revision-impact', impact)
            summary['checks']['updated_requirement_marks_case_for_review'] = bool(impact) and all(r['needsReview'] for r in impact)
            summary['checks']['historical_report_unchanged'] = api(BASE + '/runs/' + baseline_id)['reportJson'] == baseline_report
        api(CACHE + '/__evaluation/control', {'fault': 'REFERENCE'})
        conflict, conflict_profile, conflict_intent = generate('04-requirement-conflict')
        summary['checks']['conflict_retains_requirement_expectation'] = any(c['path'] in {'$.body.message', '$.message'} and json.loads(c['expectedJson']) == 'accepted' for call in conflict_intent['calls'] for c in call['checks'] if c['kind'] == 'JSON_EQUALS') and any(b['implementationConflict'] for b in conflict_intent['requirementChecks'])
        run('04-new-requirement-vs-implementation', conflict, conflict_profile, 'REFERENCE', 'FAIL', 'FAIL')
        if req['state'] != 'RETIRED':
            req = edit(req, state='RETIRED'); save('requirement-retired', req)
        unlinked, unlinked_profile, unlinked_intent = generate('05-unlinked')
        summary['checks']['unlinked_generation_not_blocked'] = unlinked_intent['requirementSnapshot']['state'] == 'NOT_LINKED' and not unlinked_intent['requirementChecks']
        run('05-unlinked-execution', unlinked, unlinked_profile, 'REFERENCE', 'PASS', 'NOT_LINKED')
        summary['checks']['unlinked_execution_not_blocked'] = True
        summary['verdict'] = 'PASS' if all(summary['checks'].values()) else 'FAIL'
    finally:
        api(CACHE + '/__evaluation/control', {'fault': 'REFERENCE'}); api(CACHE + '/api/analysis/tasks/5')
        if req and req['state'] != 'RETIRED':
            req = edit(req, state='RETIRED'); save('requirement-retired', req)
        summary['checks']['business_data_unchanged'] = api(UPSTREAM) == original
        save('summary', summary); event(phase='finished', summary=summary)
    assert summary.get('verdict') == 'PASS', summary


if __name__ == '__main__':
    main()
