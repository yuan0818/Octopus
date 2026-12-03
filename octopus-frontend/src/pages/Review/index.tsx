import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Alert, App, Button, Collapse, Empty, Input, Modal, Select, Space, Spin, Table, Tag } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { ArrowLeftOutlined, CheckOutlined, CloseOutlined, ReloadOutlined, UndoOutlined } from '@ant-design/icons';
import { reviewApi } from '../../api/review';
import { queryApi } from '../../api/query';
import { projectOptions } from '../../components/projectOptions';
import type { ProjectInfo } from '../../types';
import { severityColor } from '../../theme';
import { decisionColors, decisionCounts, decisionLabels, decisionRequest, findingDecision, findingReferences, readReviewReport, sessionColors, sessionLabels } from './reviewModel';
import type { FindingDecision, ReviewFinding, ReviewSessionRecord } from './reviewModel';
import ReviewReport from './ReviewReport';
import AgentEntry from '../AgentWorkspace/AgentEntry';
import './review.css';

const errorText = (error: unknown) => error instanceof Error ? error.message : '请求未完成，请重试';
const dateText = (date?: string | null) => date ? new Date(date).toLocaleString('zh-CN') : '—';

export default function ReviewPage() {
  const { message } = App.useApp();
  const [searchParams, setSearchParams] = useSearchParams();
  const sessionId = searchParams.get('session');
  const [projects, setProjects] = useState<ProjectInfo[]>([]);
  const [projectId, setProjectId] = useState<string>(); const [status, setStatus] = useState<string>();
  const [query, setQuery] = useState(''); const [queryInput, setQueryInput] = useState('');
  const [page, setPage] = useState(1); const [pageSize, setPageSize] = useState(20); const [revision, setRevision] = useState(0);
  const [sessions, setSessions] = useState<ReviewSessionRecord[]>([]); const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true); const [listError, setListError] = useState('');
  const [detail, setDetail] = useState<ReviewSessionRecord | null>(null); const [findings, setFindings] = useState<ReviewFinding[]>([]);
  const [detailLoading, setDetailLoading] = useState(false); const [detailError, setDetailError] = useState('');
  const [decisionFilter, setDecisionFilter] = useState<FindingDecision | 'ALL'>('ALL');
  const [rejecting, setRejecting] = useState<ReviewFinding | null>(null); const [reason, setReason] = useState('');
  const [saving, setSaving] = useState(false); const mutationLock = useRef(false); const detailGeneration = useRef(0);

  useEffect(() => { let alive = true; void queryApi.projects().then(r => { if (alive) setProjects(r.data || []); }).catch(() => {}); return () => { alive = false; }; }, []);
  useEffect(() => {
    if (sessionId) return;
    // Reset the visible result when starting a different server query.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    let alive = true; setLoading(true); setListError(''); setSessions([]);
    void reviewApi.getSessionsPaged(projectId, { status, anchorClass: query || undefined, page: page - 1, size: pageSize }).then(data => {
      if (alive) { setSessions(data.content || []); setTotal(data.totalElements || 0); }
    }).catch(e => { if (alive) { setListError(errorText(e)); setTotal(0); } }).finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, [sessionId, projectId, status, query, page, pageSize, revision]);
  useEffect(() => {
    // Clear the previous report before fetching another immutable report.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    let alive = true; detailGeneration.current++; setDetail(null); setFindings([]); setDetailError(''); setRejecting(null); setReason(''); setDecisionFilter('ALL');
    if (!sessionId) return;
    setDetailLoading(true);
    void Promise.all([reviewApi.getSessionDetail(sessionId), reviewApi.getSessionFindings(sessionId)]).then(([record, items]) => {
      if (alive) { setDetail(record); setFindings(items || []); }
    }).catch(e => { if (alive) setDetailError(errorText(e)); }).finally(() => { if (alive) setDetailLoading(false); });
    return () => { alive = false; };
  }, [sessionId, revision]);

  const decide = async (finding: ReviewFinding, decision: FindingDecision, note = '') => {
    if (mutationLock.current || !detail || detail.status !== 'COMPLETED') return;
    let request; try { request = decisionRequest(finding, decision, note); } catch (e) { message.error(errorText(e)); return; }
    mutationLock.current = true; setSaving(true); const generation = detailGeneration.current;
    try {
      const updated = await reviewApi.decideFinding(request.sessionId, request.findingId, request.decision, request.reason, request.expectedVersion);
      if (generation === detailGeneration.current) { setFindings(items => items.map(item => item.id === updated.id ? updated : item)); setRejecting(null); setReason(''); setDetailError(''); message.success(decision === 'PENDING' ? '已恢复为待处理' : decisionLabels[decision]); }
    } catch (e) { if (generation === detailGeneration.current) setDetailError(errorText(e)); }
    finally { mutationLock.current = false; setSaving(false); }
  };
  const projectLabel = (id: string) => { const p = projects.find(p => String(p.id) === id); return p ? `${p.repositoryName || p.projectName} / ${p.modulePath || p.projectName}` : `项目 ${id}`; };
  const openDetail = (record: ReviewSessionRecord) => setSearchParams({ session: record.id });
  const columns: ColumnsType<ReviewSessionRecord> = [
    { title: '仓库 / 模块', dataIndex: 'projectId', width: 200, render: (id: string) => <span>{projectLabel(id)}</span> },
    { title: '审查入口', key: 'entry', render: (_, row) => <button className="rv-record-link" onClick={() => openDetail(row)}><strong>{row.anchorClass?.split('.').pop()}#{row.anchorMethod}</strong><small>{row.commitId?.slice(0, 12) || '未记录版本'}</small></button> },
    { title: '执行状态', dataIndex: 'status', width: 100, render: (value: string) => <Tag color={sessionColors[value]}>{sessionLabels[value] || value}</Tag> },
    { title: '摘要', dataIndex: 'summary', ellipsis: true, render: (value: string) => value || '—' },
    { title: '时间', dataIndex: 'createdAt', width: 174, render: dateText },
    { title: '操作', width: 104, render: (_, row) => <Button type="link" onClick={() => openDetail(row)}>查看结果</Button> },
  ];
  const report = detail ? readReviewReport(detail) : null;
  const counts = decisionCounts(findings);
  const visibleFindings = findings.filter(f => decisionFilter === 'ALL' || findingDecision(f) === decisionFilter);

  return <div className="page-container rv-page">
    <header className="rv-page-heading"><div>{sessionId && <Button type="text" className="rv-back" icon={<ArrowLeftOutlined />} onClick={() => setSearchParams({})}>所有审查结果</Button>}<h1>{sessionId ? '审查结果详情' : '审查结果'}</h1><p>{sessionId ? '查看依据，逐条决定是否采纳建议。' : '查询审查报告，查看问题证据，处理审查建议。'}</p></div><Button icon={<ReloadOutlined />} disabled={saving} onClick={() => setRevision(value => value + 1)}>刷新</Button></header>
    {!sessionId ? <>
      <AgentEntry task="REVIEW_CODE" label="发起代码审查" goal="审查所选入口及调用链，给出源码证据、问题影响和修复建议。" />
      <section className="rv-list-filters" aria-label="筛选审查结果">
        <Select aria-label="仓库模块" allowClear showSearch optionFilterProp="label" placeholder="全部仓库模块" value={projectId} onChange={value => { setProjectId(value); setPage(1); }} options={projectOptions(projects).map(group => ({ ...group, options: group.options.map(option => ({ ...option, value: String(option.value) })) }))} />
        <Input.Search aria-label="搜索审查入口" placeholder="搜索类名或方法名" value={queryInput} onChange={e => setQueryInput(e.target.value)} onSearch={value => { setQuery(value.trim()); setPage(1); }} allowClear />
        <Select aria-label="执行状态" placeholder="全部执行状态" value={status} allowClear options={Object.entries(sessionLabels).map(([value, label]) => ({ value, label }))} onChange={value => { setStatus(value); setPage(1); }} />
      </section>
      {listError && <Alert type="error" showIcon message="审查结果加载失败" description={listError} />}
      <div className="rv-table"><Table rowKey="id" columns={columns} dataSource={sessions} loading={loading} scroll={{ x: 880 }} size="middle" locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={listError ? '结果未加载，请刷新重试' : query || status || projectId ? '没有符合筛选条件的审查结果' : '暂无审查结果'} /> }} pagination={{ current: page, pageSize, total, showSizeChanger: true, showTotal: value => `共 ${value} 份报告`, onChange: (next, size) => { setPage(next); setPageSize(size); } }} /></div>
    </> : <>
      {detailError && <Alert showIcon type="error" message="操作未完成" description={detailError} />}
      {detailLoading ? <div className="rv-loading"><Spin /></div> : detail && <>
        <section className="rv-result-meta"><div><Space wrap><Tag color={sessionColors[detail.status]}>{sessionLabels[detail.status] || detail.status}</Tag><span>{projectLabel(detail.projectId)}</span></Space><h2>{detail.anchorClass}#{detail.anchorMethod}</h2><p>版本 {detail.commitId?.slice(0, 12) || '未记录'} · {dateText(detail.createdAt)}</p></div><span>{detail.model}</span></section>
        {detail.errorMessage && <Alert type="error" message={detail.errorMessage} />}
        <div className="rv-decision-header"><div><h2>审查发现与建议 <span>{findings.length}</span></h2><p>采纳表示认可该结论或建议，不代表代码已修复。</p></div><Select aria-label="建议处理状态" value={decisionFilter} onChange={setDecisionFilter} options={[{ value: 'ALL', label: `全部 · ${findings.length}` }, ...(['PENDING', 'ACCEPTED', 'REJECTED'] as const).map(value => ({ value, label: `${decisionLabels[value]} · ${counts[value]}` }))]} /></div>
        {visibleFindings.map(finding => { const state = findingDecision(finding); return <article className="rv-finding" key={finding.id}>
          <header><Space wrap><Tag color={severityColor[finding.severity]}>{finding.severity}</Tag><Tag>{finding.category}</Tag>{finding.requirementTitle && <strong>{finding.requirementTitle}</strong>}{finding.passed != null && <span className="rv-muted">原始检查：{finding.passed ? '通过' : '未通过'}</span>}</Space><Tag color={decisionColors[state]}>{decisionLabels[state]}</Tag></header>
          <p>{finding.findingText}</p><div className="rv-references">{findingReferences(finding.codeReferences).map((ref, index) => <code key={index}>{ref}</code>)}</div>{finding.suggestion && <p className="rv-suggestion">建议：{finding.suggestion}</p>}
          {state !== 'PENDING' && <div className="rv-decision-note"><strong>{decisionLabels[state]}</strong><time>{dateText(finding.decidedAt)}</time>{finding.decisionReason && <p>{finding.decisionReason}</p>}</div>}
          <footer>{state === 'PENDING' ? <Space><Button icon={<CheckOutlined />} disabled={saving || detail.status !== 'COMPLETED'} onClick={() => void decide(finding, 'ACCEPTED')}>采纳</Button><Button icon={<CloseOutlined />} disabled={saving || detail.status !== 'COMPLETED'} onClick={() => { setRejecting(finding); setReason(''); setDetailError(''); }}>拒绝</Button></Space> : <Button type="text" icon={<UndoOutlined />} disabled={saving || detail.status !== 'COMPLETED'} onClick={() => void decide(finding, 'PENDING')}>撤销处理</Button>}</footer>
        </article>; })}
        {!visibleFindings.length && <div className="rv-empty"><Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={findings.length ? '此状态下没有建议' : '没有可处理的审查发现'} /></div>}
        {report ? <Collapse className="rv-original" items={[{ key: 'report', label: '查看原始审查报告', children: <ReviewReport report={report} /> }]} /> : <Alert type="info" message="该记录没有可读取的完整报告。" />}
      </>}
    </>}
    <Modal title="拒绝审查建议" open={!!rejecting} onCancel={() => { if (!saving) setRejecting(null); }} onOk={() => rejecting && void decide(rejecting, 'REJECTED', reason)} okText="确认拒绝" cancelText="取消" confirmLoading={saving} okButtonProps={{ disabled: !reason.trim() }} cancelButtonProps={{ disabled: saving }} closable={!saving} maskClosable={!saving}>
      <p className="rv-muted">{rejecting?.findingText}</p>{detailError && <Alert type="error" showIcon message={detailError} style={{ marginBottom: 12 }} />}<Input.TextArea aria-label="拒绝原因" placeholder="说明不采纳的原因，例如已有保护、结论不适用或证据不足。" value={reason} disabled={saving} onChange={e => setReason(e.target.value)} autoSize={{ minRows: 3, maxRows: 7 }} maxLength={2000} showCount />
    </Modal>
  </div>;
}
