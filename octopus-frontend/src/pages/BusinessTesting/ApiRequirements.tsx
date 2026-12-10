import { useEffect, useState } from 'react';
import { Alert, App, Button, Checkbox, Collapse, Input, Modal, Select, Space, Tag } from 'antd';
import { requirementApi as api, requirementEdit, type RequirementVersion, type RequirementSave, type RequirementMatch } from '../../api/requirements';
import { reviewApi } from '../../api/review';
import type { ContextScope } from '../../api/projectContext';
import { errorText } from './workbenchModel';

export default function ApiRequirements({ scope, operationRef }: { scope: ContextScope; operationRef: string }) {
  const { message } = App.useApp();
  const [values, setValues] = useState<RequirementVersion[]>([]); const [selected, setSelected] = useState('');
  const [clauseIds, setClauseIds] = useState<string[]>([]); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  const [draft, setDraft] = useState<RequirementSave>(); const [matches, setMatches] = useState<RequirementMatch[]>([]);
  const [impact, setImpact] = useState<Awaited<ReturnType<typeof api.impact>>>([]);
  const [ticket, setTicket] = useState(''); const [source, setSource] = useState('jira'); const [sources, setSources] = useState<{ sourceType: string; displayName: string; configured: boolean }[]>([]);
  const current = values.find(v => v.id === selected);
  const here = (v: RequirementVersion) => v.links.find(l => l.operationRef === operationRef && l.scope.branch === scope.branch && l.scope.commitId === scope.commitId);
  const load = async () => { setValues(await api.list(scope.repositoryKey)); };
  useEffect(() => { let active = true; void api.list(scope.repositoryKey).then(v => { if (active) setValues(v); }).catch(e => { if (active) setError(errorText(e)); }); return () => { active = false; }; }, [scope.repositoryKey]);
  const perform = async (work: () => Promise<void>) => { setBusy(true); setError(''); try { await work(); } catch (e) { setError(errorText(e)); } finally { setBusy(false); } };
  const choose = (id: string) => { setSelected(id); const v = values.find(v => v.id === id); setClauseIds(v ? here(v)?.clauseIds || [] : []); setMatches([]); setImpact([]); };
  const fresh = (): RequirementSave => ({ repositoryKey: scope.repositoryKey, title: '', sourceType: 'MANUAL', sourceKey: '', sourceUrl: '', originalText: '', state: 'ACTIVE', clauses: [{ id: 'AC1', text: '' }], links: [] });
  const edit = (v?: RequirementVersion) => { setDraft(v ? requirementEdit(v) : fresh()); void reviewApi.fetchRequirementSources().then(setSources).catch(() => {}); };
  const saveDraft = () => perform(async () => {
    if (!draft) return;
    const ids = draft.clauses.map(c => c.id);
    const links = draft.id ? draft.links.map(l => ({ ...l, clauseIds: l.clauseIds.filter(id => ids.includes(id)) })).filter(l => l.clauseIds.length) : [{ scope, operationRef, clauseIds: ids, state: 'CONFIRMED' as const, reason: '用户在 API 详情中关联验收条款' }];
    const saved = await api.save({ ...draft, originalText: draft.originalText || draft.clauses.map(c => c.text).join('\n'), links });
    await load(); setSelected(saved.id); setClauseIds(here(saved)?.clauseIds || []); setDraft(undefined);
  });
  const link = () => perform(async () => {
    if (!current) return;
    const rest = current.links.filter(l => !(l.operationRef === operationRef && l.scope.branch === scope.branch && l.scope.commitId === scope.commitId));
    if (clauseIds.length) rest.push({ scope, operationRef, clauseIds, state: 'CONFIRMED', reason: '用户选择关联条款' });
    await api.save({ ...requirementEdit(current), links: rest }); await load();
  });
  const adoptMatch = (m: RequirementMatch) => perform(async () => {
    if (!current) return;
    const links = current.links.filter(l => !(l.operationRef === m.operationRef && l.scope.branch === scope.branch && l.scope.commitId === scope.commitId));
    links.push({ scope, operationRef: m.operationRef, clauseIds: m.clauseIds, reason: m.reason, state: 'CONFIRMED' }); const saved = await api.save({ ...requirementEdit(current), links }); await load();
    setClauseIds(here(saved)?.clauseIds || []); setMatches(rows => rows.filter(r => r.operationRef !== m.operationRef));
  });
  const linked = values.filter(v => v.state === 'ACTIVE' && here(v));
  return <section className="bt-contract-section" aria-label="API 关联需求">
    <h2>关联需求</h2><p>需求条款用于生成业务预期，并追溯到断言和执行结果。未关联需求也可以继续测试。</p>
    {error && <Alert type="error" showIcon message={error} />}
    {linked.length ? linked.map(v => <p key={v.id}><Button type="link" onClick={() => choose(v.id)}>{v.title} · v{v.revision}</Button><Tag>{here(v)!.clauseIds.length} 条关联</Tag></p>) : <p className="bt-muted">此 API 版本尚未关联需求，需求覆盖未知。</p>}
    <Space wrap><Select aria-label="选择需求" style={{ minWidth: 280 }} value={selected || undefined} placeholder="选择项目中的需求" options={values.map(v => ({ value: v.id, label: `${v.title} · v${v.revision}${v.state === 'RETIRED' ? ' · 已停用' : ''}` }))} onChange={choose} /><Button onClick={() => edit()}>新增需求</Button><Button disabled={busy} onClick={() => void perform(load)}>刷新需求</Button></Space>
    {current && <div style={{ marginTop: 16 }}>
      <Space wrap><strong>{current.title}</strong><Tag>需求 v{current.revision}</Tag><Button disabled={busy} onClick={() => edit(current)}>修订需求</Button><Button disabled={busy} onClick={() => void perform(async () => { const rows = (await api.recommend(current.id, scope)).matches; setMatches(rows); if (!rows.length) void message.info('未找到有足够依据的 API 关联建议。'); })}>Agent 推荐关联 API</Button><Button disabled={busy} onClick={() => void perform(async () => { const rows = await api.impact(current.id); setImpact(rows); if (!rows.length) void message.info('此需求尚未被已保存的用例引用。'); })}>查看关联用例</Button></Space>
      <p>{current.sourceType} {current.sourceKey} {current.sourceUrl && <a href={current.sourceUrl} target="_blank" rel="noreferrer">需求来源</a>}</p>
      <Checkbox.Group value={clauseIds} onChange={v => setClauseIds(v as string[])} style={{ display: 'grid', gap: 12 }} options={current.clauses.map(c => ({ value: c.id, label: `${c.id}：${c.text}` }))} />
      <Button style={{ marginTop: 12 }} disabled={busy || current.state !== 'ACTIVE'} onClick={() => void link()}>保存此 API 的条款关联</Button>
      <Collapse style={{ marginTop: 12 }} items={[{ key: 'original', label: '需求原文', children: <p style={{ whiteSpace: 'pre-wrap' }}>{current.originalText}</p> }]} />
      {matches.map(m => <article key={m.operationRef} style={{ margin: '12px 0' }}><p><strong>{m.method} {m.path}</strong> · {m.clauseIds.join('、')}</p><p>{m.reason}</p><Button disabled={busy} onClick={() => void adoptMatch(m)}>采用关联建议</Button></article>)}
      {impact.map((r, i) => <p key={i}><a href={`/business-testing/cases?flowId=${encodeURIComponent(r.flowId)}&flowRevision=${r.flowRevision}&pointId=${encodeURIComponent(r.testPointId)}`}>{r.title}</a> · {r.clauseRef} <Tag color={r.needsReview ? 'orange' : 'blue'}>{r.needsReview ? '需求已更新，待复核' : '使用当前需求版本'}</Tag></p>)}
    </div>}
    <Modal title={draft?.id ? '修订需求（保存新版本）' : '新增需求并关联此 API'} open={!!draft} width={760} onCancel={() => setDraft(undefined)} onOk={() => void saveDraft()} confirmLoading={busy} okText="保存需求" destroyOnHidden>
      {error && <Alert type="error" message={error} />}
      {draft && <Space direction="vertical" style={{ width: '100%' }}>
        <Input aria-label="需求标题" placeholder="需求标题" maxLength={300} value={draft.title} onChange={e => setDraft({ ...draft, title: e.target.value })} />
        <Space wrap><Select aria-label="需求来源" value={source} onChange={setSource} options={sources.filter(s => s.configured).map(s => ({ value: s.sourceType, label: s.displayName }))} style={{ width: 130 }} /><Input aria-label="需求工单编号" placeholder="例如 PROJ-123" value={ticket} onChange={e => setTicket(e.target.value)} /><Button disabled={busy || !ticket.trim() || !sources.some(s => s.sourceType === source && s.configured)} onClick={() => void perform(async () => { const r = await reviewApi.fetchRequirement(source, ticket); setDraft({ ...draft, title: r.title, sourceType: r.source.toUpperCase(), sourceKey: r.ticketKey, sourceUrl: r.url, originalText: r.items.map((x: { description: string }) => x.description).join('\n'), clauses: r.items.map((x: { description: string }, i: number) => ({ id: `AC${i + 1}`, text: x.description })) }); })}>从需求源导入</Button></Space>
        <Input aria-label="需求来源链接" placeholder="需求来源链接（可选）" value={draft.sourceUrl} onChange={e => setDraft({ ...draft, sourceUrl: e.target.value })} />
        <Input.TextArea aria-label="需求原文" placeholder="需求原文；手动输入时可留空，将保留下方验收条款原文" autoSize={{ minRows: 3, maxRows: 8 }} maxLength={30000} value={draft.originalText} onChange={e => setDraft({ ...draft, originalText: e.target.value })} />
        <Select aria-label="需求状态" value={draft.state} onChange={state => setDraft({ ...draft, state })} options={[{ value: 'ACTIVE', label: '生效：用于后续用例生成' }, { value: 'RETIRED', label: '停用：保留历史追溯' }]} style={{ minWidth: 280 }} />
        <strong>验收条款</strong>
        {draft.clauses.map((c, i) => <div key={c.id} style={{ width: '100%' }}><Space><span>{c.id}</span><Button type="text" disabled={draft.clauses.length === 1} onClick={() => setDraft({ ...draft, clauses: draft.clauses.filter((_, j) => i !== j) })}>移除此条款</Button></Space><Input.TextArea aria-label={`验收条款 ${c.id}`} value={c.text} maxLength={4000} autoSize={{ minRows: 2, maxRows: 6 }} onChange={e => setDraft({ ...draft, clauses: draft.clauses.map((v, j) => j === i ? { ...v, text: e.target.value } : v) })} /></div>)}
        <Button disabled={draft.clauses.length >= 100} onClick={() => setDraft({ ...draft, clauses: [...draft.clauses, { id: `AC_${crypto.randomUUID().slice(0, 8)}`, text: '' }] })}>添加验收条款</Button>
      </Space>}
    </Modal>
  </section>;
}
