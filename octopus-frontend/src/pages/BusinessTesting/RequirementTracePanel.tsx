import { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Collapse, Modal, Table, Tag } from 'antd';
import { requirementApi, type RequirementIntent, type RequirementReport, type RequirementVersion } from '../../api/requirements';
import { errorText } from './workbenchModel';
import { palette } from '../../theme';

const labels: Record<string, string> = { PASS: '通过', FAIL: '未通过', PLANNED: '已建立断言，尚未执行', NOT_RUN: '未执行', NOT_COVERED: '未覆盖', INCONCLUSIVE: '无法判定', PARTIAL: '部分覆盖' };
function planned(intent?: RequirementIntent | null): RequirementReport {
  const snapshot = intent?.requirementSnapshot;
  return { state: snapshot?.state || 'NOT_LINKED', snapshot: snapshot || null, clauses: snapshot?.clauses.map(clause => {
    const bindings = intent?.requirementChecks?.filter(b => b.clauseRef === clause.ref) || [];
    const checks = bindings.flatMap(b => b.checkIds.map(id => {
      const call = intent?.calls.find(c => c.id === b.callId);
      const check = call?.checks.find(c => c.id === id);
      let expected: unknown = call?.expectedStatus; if (id !== 'status') { try { expected = JSON.parse(check?.expectedJson || 'null'); } catch { expected = check?.expectedJson; } }
      return { callId: b.callId, operationRef: call?.operationRef || '', checkId: id, kind: check?.kind || 'STATUS_EQUALS', path: check?.path || null, expected, result: 'PLANNED', observations: [] };
    }));
    return { clause, state: checks.length ? 'PLANNED' : 'NOT_COVERED', checks, conflicts: bindings.map(b => b.implementationConflict).filter(Boolean) };
  }) || [] };
}

export default function RequirementTracePanel({ intent, report }: { intent?: RequirementIntent | null; report?: RequirementReport | null }) {
  const trace = useMemo(() => report || planned(intent), [report, intent]);
  const ids = [...new Set(trace.clauses.map(r => r.clause.requirementId))].sort().join(',');
  const [latest, setLatest] = useState<Record<string, RequirementVersion>>({}); const [error, setError] = useState(''); const [original, setOriginal] = useState<RequirementVersion>();
  useEffect(() => { let active = true; setLatest({}); setError(''); if (ids) void Promise.all(ids.split(',').map(id => requirementApi.get(id))).then(v => { if (active) setLatest(Object.fromEntries(v.map(r => [r.id, r]))); }).catch(e => { if (active) setError(errorText(e)); }); return () => { active = false; }; }, [ids]);
  return <section style={{ margin: '20px 0' }} aria-label="需求追溯">
    <h3>需求条款与断言追溯</h3>
    {!trace.clauses.length ? <p className="bt-muted">本用例未关联需求条款，需求覆盖未知；可继续按接口契约和源码进行测试。</p> : <>
      <p className="bt-muted">以下结果仅对应固定需求版本中的已关联条款。未执行或未建立断言的条款不计为通过。</p>
      {error && <Alert type="warning" message="最新需求状态暂不可用，以下仍为用例保存的需求快照" description={error} />}
      <Collapse items={trace.clauses.map(row => ({ key: row.clause.ref, label: <><strong>{row.clause.title} · {row.clause.clauseId}</strong> <Tag>v{row.clause.revision}</Tag><Tag color={row.state === 'PASS' ? 'green' : row.state === 'FAIL' ? 'red' : 'orange'}>{labels[row.state] || row.state}</Tag>{latest[row.clause.requirementId] && (latest[row.clause.requirementId].revision !== row.clause.revision || latest[row.clause.requirementId].state === 'RETIRED') && <Tag color="orange">需求已更新或停用，待复核</Tag>}</>, children: <>
        <p style={{ whiteSpace: 'pre-wrap' }}>{row.clause.text}</p>
        <Button type="link" onClick={() => void requirementApi.get(row.clause.requirementId, row.clause.revision).then(setOriginal).catch(e => setError(errorText(e)))}>查看当时的需求原文</Button>
        {row.clause.sourceUrl && <a href={row.clause.sourceUrl} target="_blank" rel="noreferrer">来源文档</a>}
        {row.conflicts.map((c, i) => <Alert key={i} type="warning" showIcon message="需求与实现差异" description={c} />)}
        {!row.checks.length ? <Alert type="info" message="尚未形成可执行断言，不能判定此条款已被验证。" /> : <Table size="small" pagination={false} rowKey={r => `${r.callId}/${r.checkId}`} dataSource={row.checks} columns={[
          { title: 'API 调用 / 断言', render: (_, r) => <>{report ? <a href={`#request-${r.callId}`}>{r.callId}</a> : r.callId}<p>{r.checkId}</p><code>{r.path || 'HTTP 状态码'}</code></> },
          { title: '需求预期', render: (_, r) => <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{JSON.stringify(r.observations.length && 'expected' in r.observations[0] ? r.observations[0].expected : r.expected, null, 2)}</pre> },
          { title: '实际结果', render: (_, r) => r.observations.length ? r.observations.map((o, i) => <pre key={i} style={{ color: o.result === 'FAIL' ? palette.errorText : undefined, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{o.valueCapture ? '采集不完整，见证据详情' : o.actualPresent ? JSON.stringify(o.actual, null, 2) : '未取得值'}</pre>) : '尚未执行' },
          { title: '检查结果', render: (_, r) => <><Tag color={r.result === 'FAIL' ? 'red' : r.result === 'PASS' ? 'green' : 'default'}>{labels[r.result] || r.result}</Tag>{!!r.observations.length && <details><summary>实际检查证据</summary><pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{JSON.stringify(r.observations, null, 2)}</pre></details>}</> },
        ]} />}
      </> }))} />
    </>}
    <Modal title={original ? `${original.title} · 需求 v${original.revision}` : '需求原文'} open={!!original} footer={null} onCancel={() => setOriginal(undefined)}><p style={{ whiteSpace: 'pre-wrap' }}>{original?.originalText}</p><small>{original?.sourceType} {original?.sourceKey}</small></Modal>
  </section>;
}
