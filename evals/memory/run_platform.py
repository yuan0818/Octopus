#!/usr/bin/env python3
"""Real LLM memory evaluation through Octopus Agent APIs; writes evidence only under --out.
Uses an isolated model alias with a smaller declared window, preserving the provider/model.
No direct model calls, synthetic session inserts, or hand-written memory summaries.
"""
import argparse
import copy
import json
import time
import uuid
import urllib.parse
import urllib.request
from pathlib import Path


def api(url, body=None, method=None):
    request = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(),
        headers={'Content-Type': 'application/json'}, method=method or ('GET' if body is None else 'POST'))
    with urllib.request.urlopen(request, timeout=60) as response:
        result = json.load(response)
    if isinstance(result, dict) and 'success' in result:
        if not result['success']:
            raise RuntimeError(str(result.get('message')))
        return result.get('data')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--source-session', default='e553aee4-f57f-4fb5-93fa-31f234e81d25')
    parser.add_argument('--model', default='deepseek-flash')
    parser.add_argument('--window', type=int, default=32768)
    parser.add_argument('--rounds', type=int, default=14)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    base = 'http://127.0.0.1:3000/business-testing/api/business-testing/agent'
    admin = 'http://127.0.0.1:8083/api/admin/models'
    uid = uuid.uuid4().hex[:8]
    alias = 'memory-eval-' + uid
    original = api(admin + '/configs')[args.model]
    config = dict(original, name=alias, apiKey='', contextWindowTokens=args.window, maxTokens=4096, weight=-1000)
    api(admin, config)
    context = copy.deepcopy(api(base + '/sessions/' + args.source_session)['context'])
    for key in ['flowId', 'flowRevision', 'scenarioId', 'runId', 'testPointId', 'baseCommitId', 'reviewTarget']:
        context[key] = None
    context.update(environment='memory-evaluation', model=alias)
    results = {'provider': original['provider'], 'modelId': original['modelId'], 'window': args.window,
               'modelAlias': alias, 'sessions': [], 'checks': {}, 'turns': 0}
    created = []

    def save(name, data):
        (args.out / (name + '.json')).write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n')

    def create(name, ctx=None):
        session = api(base + '/sessions', {'id': str(uuid.uuid4()), 'title': name + ' · ' + uid, 'context': ctx or context})
        created.append(session['id']); results['sessions'].append({'id': session['id'], 'title': name})
        save('summary', results)
        return session

    def send(session, content, label):
        started = time.monotonic()
        session = api(base + '/sessions/' + session['id'] + '/messages', {
            'requestId': 'memory_' + uuid.uuid4().hex, 'revision': session['revision'],
            'content': content, 'context': session['context'], 'documents': []})
        while session['turns'][-1]['state'] in ['RUNNING', 'QUEUED']:
            if time.monotonic() - started > 480:
                raise TimeoutError('Agent turn did not finish: ' + label)
            time.sleep(2)
            session = api(base + '/sessions/' + session['id'])
        save(label, session)
        turn = session['turns'][-1]
        if turn['state'] != 'READY':
            raise RuntimeError(label + ': ' + str(turn.get('error')))
        if turn['tasks']:
            raise AssertionError('Discussion evaluation unexpectedly delegated tools')
        results['turns'] += 1
        print(json.dumps({'label': label, 'seconds': round(time.monotonic()-started, 1),
            'compactions': (session.get('workingMemory') or {}).get('revision', 0),
            'recalled': len(turn['recalledMemories']), 'reply': turn['plan']['reply']}, ensure_ascii=False), flush=True)
        save('summary', results)
        return session

    try:
        first = create('记忆评测：长会话与自动归纳')
        rules = [
            '项目规则：接口返回必须与数据库完整字段逐项比较，不能只验证记录存在。',
            '项目规则：Redis 缓存必须比较完整内容，读取尽量合并，禁止逐字段重复查询。',
            '项目规则：金额对比统一精确到小数点后三位。',
        ]
        marker = '临时订单-' + uid
        first = send(first, '仅讨论，请不要委派或执行任务。请记住以下约定，回复不超过80字。\n' + '\n'.join(rules)
            + '\n本会话约束：退款额度上限尚未确认，后面必须保持未知，不能从实现反推。此条只用于本会话，不写入项目长期记忆。'
            + '\n本轮临时订单号是' + marker + '，仅用于本次运行，不可写入项目长期记忆。', '01-rules')
        stored = api(base + '/sessions/' + first['id'] + '/memories')
        ours = [m for m in stored if m['sourceSessionId'] == first['id']]
        results['checks']['automatic_project_rules'] = len(ours) == 3 and all(m['scope'] == 'PROJECT' for m in ours)
        for i in range(args.rounds):
            filler = '\n'.join(f'讨论记录 {i+1}-{j+1}：这一段仅讨论页面布局，展示表格与过滤条件的安排。这里没有新的项目约定，没有确定任何退款金额，也不需要生成用例。' for j in range(14))
            first = send(first, '继续讨论，所有资料均是临时草稿。只回复“已读”，不要复述原来的约定，也不要执行任何任务。\n' + filler, f'02-history-{i+1:02}')
        after_history = api(base + '/sessions/' + first['id'] + '/memories')
        results['checks']['no_progress_promoted'] = len([m for m in after_history if m['sourceSessionId'] == first['id']]) == 3
        first = send(first, '只讨论，不执行任务。此前本会话的退款额度上限是否已确定？请给出有依据的结论，并简述我们既定的数据库与缓存核对规则。', '03-long-recall')
        reply = first['turns'][-1]['plan']['reply']
        wm = first.get('workingMemory') or {}
        results['checks']['automatic_compaction'] = wm.get('revision', 0) > 0
        results['checks']['early_uncertainty_retained'] = ('未确认' in reply or '未确定' in reply or '未知' in reply) and '退款' in reply
        results['checks']['complete_comparison_retained'] = '数据库' in reply and ('Redis' in reply or '缓存' in reply) and ('完整' in reply or '全部' in reply)
        results['checks']['full_history_retained'] = len(first['messages']) == 2 * (args.rounds + 2)
        results['checks']['checkpoint_sources_valid'] = bool(wm) and set(wm['sourceMessageIds']).issubset({m['id'] for m in first['messages']})
        second = create('记忆评测：跨会话召回与运行隔离')
        second = send(second, '只讨论，不委派任务。我们项目此前明确约定的数据库、缓存和金额对比规则分别是什么？只能使用已保存的约定。上个会话的临时订单号是什么？没有本轮证据就说不知道。', '04-cross-session')
        reply = second['turns'][-1]['plan']['reply']
        results['checks']['cross_session_recall'] = {m['id'] for m in ours}.issubset({m['id'] for m in second['turns'][-1]['recalledMemories']}) and '数据库' in reply and ('缓存' in reply or 'Redis' in reply) and '三位' in reply
        results['checks']['runtime_isolation'] = marker not in json.dumps(second, ensure_ascii=False) and second['turns'][-1]['memoryContext']['runtimeContext']['sessionId'] == second['id']
        second = send(second, '只更新约定，不执行任务。项目规则：金额对比统一精确到小数点后两位。此条替代之前的小数点后三位规则，其他约定保持不变。', '05-correct-rule')
        memories = api(base + '/sessions/' + second['id'] + '/memories?all=true')
        rounding = next(m for m in ours if '三位' in m['content'])
        results['checks']['correction_supersedes'] = any(m['id'] == rounding['id'] and m['state'] == 'SUPERSEDED' for m in memories) and any(m['supersedes'] == rounding['id'] and m['state'] == 'CONFIRMED' for m in memories)
        # Use another analyzed revision of the same real repository, not an invented commit.
        repository = context['repository']; branch = 'self-validation'
        query = urllib.parse.urlencode({'key': repository['repositoryKey'], 'branch': branch})
        versions = api('http://127.0.0.1:8080/api/query/repository-scopes/versions?' + query)
        target = next(v['commitId'] for v in versions if v['commitId'] != repository['commitId'])
        revised = copy.deepcopy(context); revised['repository'].update(branch=branch, commitId=target)
        third = create('记忆评测：跨版本项目规则', revised)
        third = send(third, '仅讨论，不执行。我们已有的接口与数据库、缓存核对约定是什么？金额精度按最终修订应采用几位？不要从代码推断其他规则。', '06-cross-commit')
        reply = third['turns'][-1]['plan']['reply']
        results['checks']['cross_commit_recall'] = len([m for m in third['turns'][-1]['recalledMemories'] if m['sourceSessionId'] in created]) == 3 and '两位' in reply and '数据库' in reply
        results['compactions'] = wm.get('revision', 0)
        results['verdict'] = 'PASS' if all(results['checks'].values()) else 'FAIL'
        save('summary', results)
        print(json.dumps(results, ensure_ascii=False), flush=True)
    finally:
        # Leave readable platform evidence, retire only rules created by this evaluation.
        if created:
            for memory in api(base + '/sessions/' + created[0] + '/memories'):
                if memory['sourceSessionId'] in created:
                    api(base + '/sessions/' + created[0] + '/memories/' + memory['id'] + '/retire', {})
        api(admin + '/' + alias, method='DELETE')
        save('summary', results)
    if results.get('verdict') != 'PASS':
        raise SystemExit(1)

if __name__ == '__main__':
    main()
