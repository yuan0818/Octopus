import RepositoryArtifact from "./RepositoryArtifact";
import PrecisionPreview from './PrecisionPreview';
import DetailPage from "../../components/DetailPage";
import { ApiTestDesign } from './ApiTestDesign';
import { ApiDocumentation } from './ApiDocumentation';
import { useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import { Alert, App, Button, Drawer, Empty, Input, Modal, Select, Segmented, Spin, Tag } from 'antd';
import { ArrowRightOutlined, BookOutlined, CheckOutlined, ControlOutlined, DeploymentUnitOutlined, FolderOpenOutlined, EditOutlined, FileTextOutlined, HistoryOutlined, PaperClipOutlined, PauseOutlined, PlayCircleOutlined, PlusOutlined, RobotOutlined, SendOutlined, SettingOutlined } from '@ant-design/icons';
import { agentWorkspace, type AgentArtifact, type AgentContext, type AgentMemory, type AgentSession, type AgentSummary, type BuiltinTask, type AgentCapability } from '../../api/agentWorkspace';
import { businessTesting, type FlowRevision, type PlanningDocument, type Run, type Scenario } from '../../api/businessTesting';
import ProjectScopeFields from '../BusinessTesting/ProjectScopeFields';
import { emptyContextScope, projectContextApi } from '../../api/projectContext';
import { errorText, refOf } from '../BusinessTesting/workbenchModel';
import { PLANNING_FILE_ACCEPT, PLANNING_MAX_FILES, PLANNING_MAX_TEXT, planningFileError } from '../BusinessTesting/planningChatModel';
import { actionLabels, activeStates, contextReady, currentTurn, currentArtifacts, currentTestDesign, emptyAgentContext, flowChanges, phaseLabels, workspacePhases, stateLabels, taskLink } from './workspaceModel';
import { builtinTaskLabel, builtinTaskRequirement, capabilityOptions, capabilityRequirement, skillRequiresModel } from './builtinTasks';
import { readAgentEntry } from './entryModel';
import TaskComposer from './TaskComposer';
import ReviewTargetFields from './ReviewTargetFields';
import ImpactPreview from './ImpactPreview';
import '../BusinessTesting/workbench.css';
import './workspace.css';

export default function AgentWorkspacePage() {
  const { sessionId } = useParams();
  const location = useLocation();
  return <Workspace key={sessionId || `new:${location.key}`} sessionId={sessionId} />;
}
function Workspace({ sessionId }: { sessionId?: string }) {
  const navigate = useNavigate(); const location = useLocation(); const { message } = App.useApp();
  const [session, setSession] = useState<AgentSession | null>(null);
  const [history, setHistory] = useState<AgentSummary[]>([]); const [historyPage, setHistoryPage] = useState(0);
  const [archived, setArchived] = useState(false); const [search, setSearch] = useState(''); const [historyOpen, setHistoryOpen] = useState(false);
  const [entry] = useState(() => readAgentEntry(location.search, location.state, sessionId));
  const [context, setContext] = useState<AgentContext>(entry.context); const [contextOpen, setContextOpen] = useState(false);
  const [input, setInput] = useState(entry.goal);
  const [skills, setSkills] = useState<AgentCapability[]>([]);
  const [skillsError, setSkillsError] = useState('');
  const [builtinTask, setBuiltinTask] = useState<BuiltinTask | null>(entry.task);
  const [documents, setDocuments] = useState<PlanningDocument[]>([]); const [memories, setMemories] = useState<AgentMemory[]>([]);
  const [flows, setFlows] = useState<FlowRevision[]>([]); const [scenarios, setScenarios] = useState<Scenario[]>([]); const [runs, setRuns] = useState<Run[]>([]);
  const [models, setModels] = useState<{ name: string; modelId: string }[] | null>(null);
  const [loading, setLoading] = useState(!!sessionId); const [busy, setBusy] = useState(false); const [uploading, setUploading] = useState(false);
  const [error, setError] = useState(''); const [pollError, setPollError] = useState(''); const [view, setView] = useState('tasks'); const [panelOpen, setPanelOpen] = useState(false);
  const [projectFilter, setProjectFilter] = useState('');
  const [rename, setRename] = useState<string | null>(null);
  const [memoryDraft, setMemoryDraft] = useState<{ content: string; sourceMessageId: string; replaces?: string; scope?: 'PROJECT' | 'VERSION' } | null>(null);
  const fileInput = useRef<HTMLInputElement>(null); const messagesEnd = useRef<HTMLDivElement>(null); const lock = useRef(false);
  const pendingRequest = useRef<{ hash: string; id: string } | null>(null);
  const contextBeforeEdit = useRef(context);
  const openContext = () => { contextBeforeEdit.current = context; setContextOpen(true); };
  const turn = currentTurn(session); const working = !!turn && activeStates.has(turn.state);
  const waiting = turn?.state === 'WAITING_EXECUTION'; const locked = busy || uploading || working || waiting || !!session?.archived;
  const sameFlowContext = session && context.flowId === session.context.flowId && context.flowRevision === session.context.flowRevision && context.repository?.repositoryKey === session.context.repository?.repositoryKey;
  const contextualFlow = sameFlowContext ? session.draft?.flow || session.baseline : flows.find(f => f.definition.flowId === context.flowId && f.definition.revision === context.flowRevision)?.definition || entry.draft;
  const selectedSkill=skills.find(skill=>skill.id===builtinTask);
  const labelFor=(id: BuiltinTask)=>skills.find(skill=>skill.id===id)?.name || builtinTaskLabel(id) || id;
  const taskRequirement = builtinTask ? capabilityRequirement(selectedSkill,context,!!contextualFlow?.nodes.length) || builtinTaskRequirement(builtinTask, context, !!contextualFlow?.nodes.length) : '';
  const canSend = !!(input.trim() || documents.length || builtinTask) && contextReady(context) && !taskRequirement && !locked && !loading;

  useEffect(() => {
    let alive=true;
    const refresh=()=>agentWorkspace.skills().then(items=>{if(alive){setSkills(items);setSkillsError('');}}).catch(()=>{if(alive)setSkillsError('任务列表加载失败，请刷新页面重试。');});
    void refresh(); window.addEventListener('focus',refresh);
    return ()=>{alive=false;window.removeEventListener('focus',refresh);};
  },[]);
  useEffect(() => {
    let alive = true;
    if (sessionId) void agentWorkspace.get(sessionId).then(s => { if (alive) { setSession(s); setContext(s.context); setDocuments(s.documents); setArchived(s.archived); setLoading(false); } })
      .catch(e => { if (alive) { setError(errorText(e)); setLoading(false); } });
    return () => { alive = false; };
  }, [sessionId]);
  useEffect(() => {
    let alive = true;
    void Promise.allSettled([businessTesting.flows(), businessTesting.scenarios(), businessTesting.runs(), projectContextApi.models()]).then(results => {
      if (!alive) return;
      if (results[0].status === 'fulfilled') setFlows(results[0].value);
      if (results[1].status === 'fulfilled') setScenarios(results[1].value);
      if (results[2].status === 'fulfilled') setRuns(results[2].value);
      if (results[3].status === 'fulfilled') setModels(results[3].value);
      const failure = results.find(r => r.status === 'rejected'); if (failure?.status === 'rejected') setError(errorText(failure.reason));
    });
    return () => { alive = false; };
  }, []);
  useEffect(() => {
    let alive = true;
    void agentWorkspace.sessions(archived, historyPage).then(items => { if (alive) setHistory(items); }).catch(e => { if (alive) setError(errorText(e)); });
    return () => { alive = false; };
  }, [archived, historyPage, sessionId, turn?.state]);
  useEffect(() => {
    if (!sessionId) return;
    let alive = true;
    const timer = setInterval(() => { void agentWorkspace.get(sessionId).then(s => { if (alive) { setSession(s); setPollError(''); } }).catch(e => { if (alive) setPollError(errorText(e)); }); }, 3000);
    return () => { alive = false; clearInterval(timer); };
  }, [sessionId]);
  useEffect(() => {
    if (!sessionId) return; let alive = true;
    void agentWorkspace.memories(sessionId, true).then(items => { if (alive) setMemories(items); }).catch(e => { if (alive) setError(errorText(e)); });
    return () => { alive = false; };
  }, [sessionId, session?.context.repository?.commitId, session?.context.flowId, turn?.state]);
  useEffect(() => { if (session?.messages.length) messagesEnd.current?.scrollIntoView({ block: 'nearest' }); }, [session?.messages.length]);

  const perform = async (operation: () => Promise<void>) => {
    if (lock.current) return; lock.current = true; setBusy(true); setError('');
    try { await operation(); } catch (e) { setError(errorText(e)); } finally { lock.current = false; setBusy(false); }
  };
  const send = () => {
    if (!canSend) return;
    void perform(async () => {
      let current = session;
      if (!current) { current = await agentWorkspace.create({ id: crypto.randomUUID(), context, draft: entry.draft }); setSession(current); }
      const request = { content: input, context, documents, ...(builtinTask ? {builtinTask} : {}) };
      const hash = JSON.stringify(request);
      if (pendingRequest.current?.hash !== hash) pendingRequest.current = { hash, id: crypto.randomUUID() };
      const next = await agentWorkspace.send(current.id, { ...request, requestId: pendingRequest.current!.id, revision: current.revision });
      setSession(next); setInput(''); setBuiltinTask(null); pendingRequest.current = null;
      if (!sessionId) navigate(`/agent/${current.id}`, { replace: true });
    });
  };
  const command = (action: string, extra: { taskId?: string; title?: string; archived?: boolean } = {}) => {
    if (!session) return; void perform(async () => { setSession(await agentWorkspace.command(session.id, action, { revision: session.revision, ...extra })); });
  };
  const upload = async (files: File[]) => {
    if (!files.length || lock.current) return; lock.current = true; setUploading(true); setError('');
    const added = [...documents]; const failures: string[] = [];
    try {
      for (const file of files) {
        if (added.length >= PLANNING_MAX_FILES) { failures.push('最多添加 6 个参考文件'); break; }
        const problem = planningFileError(file); if (problem) { failures.push(`${file.name}：${problem}`); continue; }
        try {
          const document = await businessTesting.uploadPlanningDocument(file);
          if (added.reduce((sum, d) => sum + d.content.length, 0) + document.content.length > PLANNING_MAX_TEXT) { failures.push(`${file.name}：参考文件文字总量超过 8 万字`); continue; }
          added.push(document); setDocuments([...added]);
        } catch (e) { failures.push(`${file.name}：${errorText(e)}`); }
      }
    } finally { setError(failures.join('\n')); setUploading(false); lock.current = false; }
  };
  const projectKeys = [...new Set(history.map(h => h.context.repository?.repositoryKey).filter((key): key is string => !!key))];
  const visibleHistory = history.filter(h => h.title.toLowerCase().includes(search.toLowerCase()) && (!projectFilter || h.context.repository?.repositoryKey === projectFilter));
  const repositoryName = (key: string) => key.split('/').filter(Boolean).at(-1)?.replace(/\.git$/, '') || key;
  const describeContext = (c: AgentContext) => [
    c.repository?.repositoryKey && `${repositoryName(c.repository.repositoryKey)} · ${c.repository.branch || '待选分支'} @ ${c.repository.commitId?.slice(0, 8) || '待选提交'}`,
    c.repository?.modulePaths?.length && `模块：${c.repository.modulePaths.join('、')}`,
    c.reviewTarget?.className && `审查入口：${c.reviewTarget.className}.${c.reviewTarget.methodName || '待选方法'}`,
    c.flowId && `链路：${flows.find(f => f.definition.flowId === c.flowId && f.definition.revision === c.flowRevision)?.definition.name || c.flowId} · v${c.flowRevision}`,
    c.baseCommitId && `基线：${c.baseCommitId.slice(0, 8)}`, c.testPointId && `测试点：${c.testPointId}`, c.scenarioId && `场景：${c.scenarioId.slice(0, 8)}`, c.runId && `运行：${c.runId.slice(0, 8)}`,
    `环境：${c.environment || '未选择'}`, c.model && `模型：${c.model}`,
  ].filter(Boolean).join(' / ');
  const hasContext = !!(context.repository || context.flowId || context.scenarioId || context.runId || context.model || context.environment !== 'test');
  const repositoryTask = builtinTask === 'ANALYZE_REPOSITORY' || builtinTask === 'QUERY_REPOSITORY';
  const starters: { task: BuiltinTask; goal: string }[] = repositoryTask ? [
    { task: 'ANALYZE_REPOSITORY', goal: '梳理入口到各业务模块的调用关系，核对鉴权、配置和数据流转规则，保留源码证据与待确认项。' },
    { task: 'QUERY_REPOSITORY', goal: '根据已采用背景，说明入口有哪些签名、加密和请求头要求，并列出依据与待确认项。' },
  ] : [
    { task: 'GENERATE_CASES', goal: '从订单仓库建立登录、下单和支付确认链路' },
    { task: 'GENERATE_CASES', goal: '对比新版本契约，更新已有链路并保留人工配置' },
    { task: 'GENERATE_CASES', goal: '给现有链路补上退款功能和异常场景' },
    { task: 'REGRESSION', goal: '分析版本变更的影响，确认后执行回归并汇总结果' },
  ];
  const historyPanel = <div className="aw-history-content">
    <Link className="aw-brand" to="/agent" onClick={() => setHistoryOpen(false)} aria-label="Octopus Agent 首页"><span><DeploymentUnitOutlined /></span><div><strong>Octopus</strong><small>Agent 工作区</small></div></Link>
    <div className="aw-history-top"><strong>对话历史</strong><Button type="text" icon={<PlusOutlined />} aria-label="新建会话" onClick={() => { setHistoryOpen(false); setInput(''); setDocuments([]); setBuiltinTask(null); setContext(emptyAgentContext()); navigate('/agent'); }}>新会话</Button></div>
    <Input.Search aria-label="搜索当前页会话" placeholder="搜索当前页会话" value={search} onChange={e => setSearch(e.target.value)} allowClear />
    {!!projectKeys.length && <Select aria-label="筛选当前页项目" value={projectFilter} onChange={setProjectFilter} options={[{ value: '', label: '全部项目' }, ...projectKeys.map(key => ({ value: key, label: repositoryName(key), title: key }))]} />}
    <Segmented size="small" block value={archived ? 'archived' : 'active'} options={[{ value: 'active', label: '最近' }, { value: 'archived', label: '已归档' }]} onChange={v => { setArchived(v === 'archived'); setHistoryPage(0); }} />
    <nav className="aw-session-list" aria-label="对话历史">{visibleHistory.map(h => <button type="button" key={h.id} className={h.id === sessionId ? 'is-active' : ''} onClick={() => { setHistoryOpen(false); navigate(`/agent/${h.id}`); }}>
      <strong>{h.title}</strong><small><span>{stateLabels[h.state] || h.state}</span>{new Date(h.updatedAt).toLocaleDateString('zh-CN')}</small>
    </button>)}{!visibleHistory.length && <p className="aw-muted">{search || projectFilter ? '当前页没有匹配的会话' : archived ? '暂无归档会话' : '发送目标后，会话会保存在这里。'}</p>}</nav>
    <div className="aw-history-paging"><Button size="small" disabled={!historyPage} onClick={() => setHistoryPage(p => p - 1)}>上一页</Button><span>{historyPage + 1}</span><Button size="small" disabled={history.length < 50} onClick={() => setHistoryPage(p => p + 1)}>下一页</Button></div>
  </div>;

  const testDesign = currentTestDesign(session);
  const outputs = currentArtifacts(session);
  const outputIds = new Set(outputs.map(artifact => artifact.id));
  const historicalArtifacts = session?.artifacts.filter(artifact => !outputIds.has(artifact.id)) || [];
  const currentFlow = session?.draft?.flow || session?.baseline || entry.draft;
  const caseViewLabel = session?.draft?.flow || entry.draft ? '用例草稿' : testDesign ? '测试设计' : session?.baseline ? '关联用例' : undefined;
  const inspectorTabs = [
    { value: 'tasks', label: '任务进展' },
    ...(caseViewLabel ? [{ value: 'flow', label: caseViewLabel }] : []),
    { value: 'memory', label: '记忆' },
  ];
  const inspectorView = view === 'flow' && !caseViewLabel ? 'tasks' : view;
  const operationLabels = new Map(session?.draft?.operations.map(o => [refOf(o), `${o.method} ${o.path}`]) || []);
  const lastAssistant = session?.messages.findLast(m => m.role === 'assistant');
  const remember = (content: string, sourceMessageId: string, replaces?: string) => setMemoryDraft({ content: content.slice(0, 2000), sourceMessageId, replaces });
  const openPanel = (nextView: string) => { setView(nextView); setPanelOpen(true); };
  const closePanel = () => { setPanelOpen(false); document.getElementById('aw-panel-toggle')?.focus(); };
  const completedTasks = turn?.tasks.filter(task => task.state === 'COMPLETED').length || 0;
  const activeTask = turn?.tasks.find(task => task.state !== 'COMPLETED');
  const flowPreview = !currentFlow ? <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="生成用例后，流程、预期与待确认项会出现在这里" /> : <><h2>{currentFlow.name}</h2>
              {session?.draft && <div className="aw-change-list"><strong>相对基线的变更</strong><ul>{flowChanges(session).map((change, i) => <li key={i}>{change}</li>)}</ul></div>}
              {currentFlow.steps?.map((step, i) => <article className="aw-flow-step" key={step.id}><header><span>{i + 1}</span><strong>{step.label}</strong><Tag>{step.mode === 'PARALLEL' ? '并行' : '串行'}</Tag></header>{step.calls.map(call => <p key={call.id}>{operationLabels.get(call.operationRef) || call.label}</p>)}</article>)}
              {!!currentFlow.testPoints.length && <section aria-label="草稿中的用例"><h3>用例 · {currentFlow.testPoints.length}</h3>{currentFlow.testPoints.map(point => <details key={point.id}><summary>{point.title}</summary><pre>{JSON.stringify({ inputs: point.inputOverrides, assertions: point.assertions }, null, 2)}</pre></details>)}</section>}
              {!!session?.draft?.plan.questions.length && <Alert type="warning" message="待确认问题" description={<ul>{session.draft.plan.questions.map((q, i) => <li key={i}>{q}</li>)}</ul>} />}
              {!!session?.draft?.repository?.warnings.length && <Alert type="info" message="分析范围" description={<ul>{session.draft.repository.warnings.map((w, i) => <li key={i}>{w}</li>)}</ul>} />}
              {session?.draft && <Button type="primary" block disabled={working || busy} icon={<CheckOutlined />} onClick={() => void perform(async () => { const next = session.applied ? session : await agentWorkspace.apply(session.id, session.revision); setSession(next); navigate(`/business-testing/flows?flowId=${encodeURIComponent(next.applied!.definition.flowId)}&flowRevision=${next.applied!.definition.revision}`); })}>{session.applied ? '打开已保存草稿' : '采用用例草稿并进入编辑器'}</Button>}
            </>;
  const caseSet = (data: Record<string, unknown>) => <section aria-label="独立用例集合">
    <p>{String(data.reviewable || 0)} / {String(data.total || 0)} 项可审阅 · 尚未执行</p>
    {(Array.isArray(data.cases) ? data.cases : []).map((row: { designItemId: string; title: string; flowId?: string; flowRevision?: number; state: string; questions?: string[]; preconditions?: string[]; issues?: { message: string }[] }) => <article className="aw-flow-step" key={row.designItemId}>
      <header><strong>{row.designItemId} · {row.title}</strong><Tag color={row.state === 'REVIEWABLE' ? 'blue' : 'orange'}>{row.state === 'CONFIRMED' ? '已确认' : row.state === 'REVIEWABLE' ? '待审阅' : row.state === 'NOT_AUTOMATED' ? '设计待补全' : '配置待补全'}</Tag></header>
      {!!row.preconditions?.length && <details><summary>执行前条件 · 运行时验证</summary><ul>{row.preconditions.map((text, i) => <li key={i}>{text}</li>)}</ul></details>}
      {!!row.questions?.length && <ul>{row.questions.map((text, i) => <li key={i}>{text}</li>)}</ul>}
      {!!row.issues?.length && <ul>{row.issues.map((issue, i) => <li key={i}>{issue.message}</li>)}</ul>}
      {row.flowId && session?.drafts?.some(c => c.flow.flowId === row.flowId) && <Button disabled={working || busy} onClick={() => void perform(async () => {
        const next = session.appliedCases?.[row.flowId!] ? session : await agentWorkspace.apply(session.id, session.revision, row.flowId); setSession(next);
        const saved = next.appliedCases![row.flowId!]; navigate(`/business-testing/flows?flowId=${encodeURIComponent(saved.definition.flowId)}&flowRevision=${row.flowRevision ?? saved.definition.revision}`);
      })}>{session.appliedCases?.[row.flowId] ? '打开已保存用例' : '审阅此用例'}</Button>}
    </article>)}
  </section>;
  const renderArtifact = (a: AgentArtifact) => <details className="aw-artifact" key={a.id}><summary>{a.title}<span>{new Date(a.createdAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}</span></summary>{a.kind === 'REPOSITORY' ? <RepositoryArtifact data={a.data} /> : a.kind === 'PRECISION_COVERAGE' ? <PrecisionPreview data={a.data} /> : a.kind === 'PRECISION_PLAN' ? <><PrecisionPreview data={a.data.report as Record<string, unknown>} />{caseSet(a.data)}</> : a.data.format === 'CASE_SET' ? caseSet(a.data) : a.kind === 'CHECK' ? <ValidationReport data={a.data} /> : a.kind === 'API_DOCUMENTATION' ? <ApiDocumentation key={String(a.data.digest || a.id)} data={a.data} /> : a.kind === 'CASES' && Array.isArray(a.data.testItems) ? <ApiTestDesign data={a.data} /> : a.kind === 'IMPACT' ? <ImpactPreview data={a.data} flows={flows} /> : <pre>{JSON.stringify(a.data, null, 2)}</pre>}{a.kind === 'CASES' && typeof a.data.flowId === 'string' && a.data.draft === true && outputIds.has(a.id) && currentFlow?.flowId === a.data.flowId && <Button type="link" onClick={() => openPanel('flow')}>审阅用例草稿</Button>}{a.kind === 'CASES' && typeof a.data.flowId === 'string' && a.data.draft !== true && <Button type="link" onClick={() => navigate(`/business-testing/flows?flowId=${encodeURIComponent(a.data.flowId as string)}&flowRevision=${a.data.flowRevision}&caseTaskId=${encodeURIComponent(a.data.taskId as string)}`)}>审阅并采用用例候选</Button>}{a.kind === 'REVIEW' && typeof a.data.sessionId === 'string' && <Button type="link" onClick={() => navigate(`/review?session=${encodeURIComponent(a.data.sessionId as string)}`)}>查看审查结果与建议</Button>}{typeof a.data.batchId === 'string' && <Button type="link" onClick={() => navigate(`/business-testing/results?view=batches&id=${encodeURIComponent(a.data.batchId as string)}`)}>查看回归结果</Button>}{typeof a.data.runId === 'string' && <Button type="link" onClick={() => navigate(`/business-testing/runs?runId=${encodeURIComponent(a.data.runId as string)}`)}>查看运行详情</Button>}</details>;
  const inspector = <div className="aw-inspector-content" id="aw-inspector">
          <Segmented block value={inspectorView} onChange={setView} options={inspectorTabs} />
          <div className="aw-inspector-body">
            {inspectorView === 'tasks' && <>{!turn ? <div className="aw-inspector-empty"><RobotOutlined /><h3>从目标到可检查的结果</h3><p>这里会展示任务进度、校验结果和相关证据。</p></div> : <>
              <div className="aw-phase-track">{workspacePhases(turn).map(p => <span key={p} className={(turn.state === 'READY' ? 'COMPLETED' : turn.phase) === p ? 'is-active' : ''}>{phaseLabels[p]}</span>)}</div>
              <div className="aw-task-status"><Tag color={turn.state === 'READY' ? 'success' : turn.state === 'FAILED' ? 'error' : 'processing'}>{turn.state === 'READY' && turn.delivery ? (turn.delivery.state === 'COMPLETE' ? '设计已交付 · 未执行' : '编排结束 · 部分交付') : stateLabels[turn.state] || turn.state}</Tag>
                {['PAUSED', 'FAILED', 'NEEDS_INPUT', 'WAITING_REVIEW'].includes(turn.state) && <Button size="small" icon={<PlayCircleOutlined />} disabled={busy || session?.archived} onClick={() => command('resume')}>继续任务</Button>}</div>
              {turn.tasks.map((task, i) => <article className="aw-task" key={task.id}><header><span>{String(i + 1).padStart(2, '0')}</span><strong>{actionLabels[task.plan.action] || task.plan.action}</strong><Tag>{stateLabels[task.state] || task.state}</Tag></header><p>{task.plan.goal}</p><small>{task.plan.reason}</small>{task.result && <p className="aw-task-result">{task.result}</p>}{taskLink(task) && <Button type="link" size="small" onClick={() => navigate(taskLink(task)!)}>查看专业任务 <ArrowRightOutlined /></Button>}</article>)}
              {!!turn.events.length && <details className="aw-details"><summary>本轮工作记录</summary>{turn.events.map((event, i) => <p key={i}><time>{new Date(event.at).toLocaleTimeString('zh-CN')}</time> {event.message}</p>)}</details>}
            </>}
              {!!outputs.length && <><h3 className="aw-section-title">本轮产物与证据</h3>{outputs.toReversed().map(renderArtifact)}</>}
              {!!historicalArtifacts.length && <details className="aw-details"><summary>历史产物 · {historicalArtifacts.length}</summary>{historicalArtifacts.toReversed().map(renderArtifact)}</details>}
              {session && session.turns.length > 1 && <details className="aw-details"><summary>之前的任务轮次 · {session.turns.length - 1}</summary>{session.turns.slice(0, -1).toReversed().map(t => <div key={t.id}><strong>{t.goal}</strong><p>{stateLabels[t.state] || t.state} · {t.tasks.length} 项任务</p>{t.tasks.map(task => <p key={task.id}>{actionLabels[task.plan.action]}：{task.result || stateLabels[task.state]}</p>)}</div>)}</details>}
            </>}
            {inspectorView === 'flow' && <>
              {testDesign && <section aria-label="本轮测试设计"><h3>本轮测试设计</h3><ApiTestDesign data={testDesign.data} /></section>}
              {testDesign && currentFlow && !turn?.draft ? <details className="aw-details"><summary>之前的链路草稿 · 本轮未更新</summary><p className="aw-muted">以下草稿和待确认项来自之前的链路规划；本轮源码取证的结论请查看上方测试设计。</p>{flowPreview}</details> : (!testDesign || currentFlow) && flowPreview}
            </>}
            {inspectorView === 'memory' && <>
              <h3>会话工作记忆</h3><p className="aw-muted">接近模型窗口预算时自动归纳，原始消息与来源保留。执行变量独立保存，不依靠摘要恢复。</p>
              {turn?.memoryContext?.workingMemory ? <article className="aw-memory"><Tag color="blue">已自动归纳 · 第 {turn.memoryContext.workingMemory.revision} 版</Tag><p>{turn.memoryContext.workingMemory.content.summary}</p>
                {[['保留约束', turn.memoryContext.workingMemory.content.constraints], ['已确认决定', turn.memoryContext.workingMemory.content.decisions], ['未解决事项', turn.memoryContext.workingMemory.content.openQuestions]].map(([label, notes]) => <div key={String(label)}><strong>{String(label)}</strong>{(notes as { text: string }[]).map((n, i) => <p key={i}>{n.text}</p>)}</div>)}
                <small>覆盖 {turn.memoryContext.workingMemory.sourceMessageIds.length} 条消息 · {turn.memoryContext.workingMemory.model}</small></article> : <p className="aw-muted">本轮直接使用原文，尚未达到归纳阈值。</p>}
              {turn?.memoryContext?.budget && <p className="aw-muted">输入预算 {turn.memoryContext.budget.inputTokens.toLocaleString()} tokens · 本轮估算 {turn.memoryContext.budget.estimatedTokens.toLocaleString()}</p>}
              <h3>运行上下文</h3><p className="aw-muted">环境：{turn?.context.environment || '未选择'} · 运行：{turn?.context.runId || '尚未关联'}。变量绑定、响应与查询证据按本次执行隔离。</p>
              <h3>本轮使用的项目记忆</h3><p className="aw-muted">明确的项目规则可自动保存并跨会话、跨提交使用；源码事实仅用于其版本。推测不会自动确认为业务规则。</p>
              {turn?.recalledMemories.length ? turn.recalledMemories.map(m => <article className="aw-memory" key={m.id}><p>{m.content}</p><small>{m.scope === 'PROJECT' ? '项目通用规则' : `版本事实 · ${m.context.repository?.commitId.slice(0, 8)}`} · {m.kind === 'USER_RULE' ? '来自用户原文' : m.kind === 'USER_BACKGROUND' ? '背景问题与用户补充' : m.kind === 'SOURCE_FACT' ? '来自已采用源码分析' : '用户确认'}</small></article>) : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="本轮尚未引用长期记忆" />}
              {!!turn?.plan?.memorySuggestions.length && <><h3>建议记住</h3>{turn.plan.memorySuggestions.map((m, i) => <article className="aw-memory" key={i}><p>{m}</p><Button size="small" disabled={!lastAssistant || !session?.context.repository?.commitId} onClick={() => remember(m, lastAssistant!.id)}>检查并记住</Button></article>)}</>}
              <h3>当前范围的长期记忆</h3>{!memories.some(m => m.state === 'CONFIRMED') && <p className="aw-muted">当前没有生效的长期记忆；本轮曾使用的记忆保留在上方。</p>}{memories.filter(m => m.state === 'CONFIRMED').map(m => <article className={`aw-memory${m.state !== 'CONFIRMED' ? ' is-retired' : ''}`} key={m.id}><p>{m.content}</p><small>{m.state === 'CONFIRMED' ? '已确认' : m.state === 'SUPERSEDED' ? '已被修订' : '已停用'} · {m.scope === 'PROJECT' ? '项目通用' : m.context.repository?.commitId.slice(0, 8)}</small>
                <div><Button type="link" size="small" onClick={() => navigate(['SOURCE_FACT', 'USER_BACKGROUND'].includes(m.kind || '') ? `/background/tasks?task=${m.sourceMessageId}` : `/agent/${m.sourceSessionId}`)}>来源会话</Button>{m.state === 'CONFIRMED' && <><Button type="text" size="small" disabled={!lastAssistant} onClick={() => { remember(m.content, lastAssistant!.id, m.id); setMemoryDraft({ content: m.content, sourceMessageId: lastAssistant!.id, replaces: m.id, scope: m.scope || 'VERSION' }); }}>纠正</Button><Button type="text" size="small" disabled={busy} onClick={() => void perform(async () => { await agentWorkspace.retire(session!.id, m.id); setMemories(await agentWorkspace.memories(session!.id, true)); })}>停用</Button></>}</div></article>)}
              {memories.some(m => m.state !== 'CONFIRMED') && <details className="aw-details"><summary>已修订或停用的记忆 · {memories.filter(m => m.state !== 'CONFIRMED').length}</summary>{memories.filter(m => m.state !== 'CONFIRMED').map(m => <article className="aw-memory is-retired" key={m.id}><p>{m.content}</p><small>{m.state === 'SUPERSEDED' ? '已被修订' : '已停用'}</small><Button type="link" size="small" onClick={() => navigate(['SOURCE_FACT', 'USER_BACKGROUND'].includes(m.kind || '') ? `/background/tasks?task=${m.sourceMessageId}` : `/agent/${m.sourceSessionId}`)}>来源会话</Button></article>)}</details>}
            </>}
          </div>
  </div>;
  return <div className="agent-workspace">

    <aside className="aw-history">{historyPanel}</aside>
    <main className="aw-work" data-detail-page-root>
      <header className="aw-header"><div className="aw-heading"><Button className="aw-history-trigger" type="text" icon={<HistoryOutlined />} aria-label="打开会话历史" onClick={() => setHistoryOpen(true)} /><span className="aw-logo"><RobotOutlined /></span>
        <div><h1>{session?.title || 'Agent 工作区'}</h1><p>描述目标，逐步完成任务并检查产物与证据</p></div></div>
        <div className="aw-header-actions">{session && <><Button type="text" icon={<EditOutlined />} aria-label="重命名会话" onClick={() => setRename(session.title)} /><Button type="text" disabled={working || waiting || busy} onClick={() => command('archive', { archived: !session.archived })}>{session.archived ? '恢复会话' : '归档'}</Button></>}
          <Button id="aw-panel-toggle" icon={<FolderOpenOutlined />} aria-expanded={panelOpen} aria-controls="aw-inspector" onClick={() => { if (!panelOpen) setView(testDesign ? 'flow' : 'tasks'); setPanelOpen(open => !open); }}>任务与产物{session?.artifacts.length ? ` · ${session.artifacts.length}` : ''}</Button>
          <Link className="aw-console-link" to="/console"><ControlOutlined /> 专业控制台</Link></div>
      </header>
      <div className="aw-context-bar"><span className="aw-repository" title={context.repository?.repositoryKey}><FolderOpenOutlined /> {context.repository?.repositoryKey ? repositoryName(context.repository.repositoryKey) : '未选择仓库'}</span>
        {context.repository?.repositoryKey && <span>{context.repository.branch || '待选分支'} · {context.repository.commitId.slice(0, 8) || '待选提交'}</span>}
        {currentFlow && <Tag>{currentFlow.name || '已有链路'} · v{currentFlow.revision}</Tag>}<span>环境：{context.environment || '未选择'}</span>
      </div>
      {session?.archived && <Alert banner type="info" message="此会话已归档，恢复后可以继续对话。" />}
      <div className="aw-body">
        <section className="aw-chat" aria-label="Agent 对话">
          <div className="aw-messages" role="log" aria-live="polite"><div className="aw-conversation">
            {loading ? <div className="aw-loading"><Spin /> 正在恢复会话…</div> : !session?.messages.length ? <div className="aw-welcome"><h2>{repositoryTask ? '这次想了解仓库的哪一部分？' : '这次想完成什么？'}</h2>
              <p>{repositoryTask ? '补充希望查明的问题，或上传参考文件。分析进度、结果和后续追问会保存在同一会话中；新结论需审阅并采用后才更新仓库背景。' : '在输入框旁选择任务上下文，输入 @ 委派任务，或直接描述目标。对话、参考文件、任务进度和产物都会保存。'}</p>
              <div className="aw-starters">{starters.filter(({task})=>skills.some(s=>s.id===task)).map(({ task, goal }) => <button key={goal} type="button" onClick={() => { setInput(`${repositoryTask && context.repository?.modulePaths?.length ? `重点关注模块：${context.repository.modulePaths.join('、')}。\n` : ''}${goal}`); setBuiltinTask(task); }}><span>@{labelFor(task)}</span>{goal}<ArrowRightOutlined /></button>)}</div>
            </div> : session.messages.map(m => <article className={`aw-message is-${m.role}`} key={m.id}><div className="aw-message-label">{m.role === 'user' ? '你' : <><RobotOutlined /> Octopus</>}<time>{new Date(m.createdAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}</time></div>
              <div className="aw-bubble"><p>{m.content}</p>{!!m.files?.length && <div className="aw-message-files">{m.files.map((f, i) => <span key={i}><FileTextOutlined /> {f}</span>)}</div>}</div>
              {m.role === 'user' && session.turns.filter(t => t.id === m.turnId).map(t => <details className="aw-message-context" key={t.id}><summary>{t.skill ? <strong>@{t.skill.name} · </strong> : t.builtinTask && <strong>@{builtinTaskLabel(t.builtinTask)} · </strong>}本轮上下文</summary><p>{describeContext(t.context)}</p></details>)}
              {m.role === 'user' && session.turns.find(t => t.id === m.turnId)?.documents?.map((d, i) => <details className="aw-document" key={i}><summary><FileTextOutlined /> 查看 {d.name}</summary><pre>{d.content}</pre></details>)}
              <Button type="text" size="small" icon={<BookOutlined />} disabled={!session.context.repository?.commitId} onClick={() => remember(m.content, m.id)}>记住</Button>
            </article>)}
            {working && <div className="aw-thinking" role="status"><Spin size="small" />{phaseLabels[turn!.phase] || '处理中'} · 任务进度已保存，可以离开后继续查看</div>}
            {turn?.error && <Alert type="error" showIcon message="本轮任务未完成" description={turn.error} action={<Button size="small" disabled={busy || working || session?.archived} onClick={() => command('resume')}>继续重试</Button>} />}
            {turn?.state === 'WAITING_REVIEW' && <Alert type="info" showIcon message="缺口用例待审阅" description="请在产物中审阅并确认补充用例，完成后继续。随后会展示固定的执行清单，供你确认环境与范围。" action={<Button disabled={busy} onClick={() => command('resume')}>审阅完成，继续</Button>} />}
            {waiting && turn?.tasks.find(t => t.precisionSelection)?.precisionSelection && (() => { const selection = turn.tasks.find(t => t.precisionSelection)!.precisionSelection!; return <section className="aw-artifact" aria-label="确认执行清单"><h3>本次执行清单 · {selection.impact.testPoints.length} 项</h3><p>确认编号：<code>{selection.digest.slice(0, 16)}</code>。执行时沿用以下固定版本，完整保留前置步骤与清理。</p><details><summary>查看用例与选择原因</summary><ul>{selection.impact.testPoints.map(p => <li key={`${p.flowId}@${p.flowRevision}#${p.testPointId}`}>{p.flowId} · v{p.flowRevision} · {p.testPointId}<p>{p.reason}</p></li>)}</ul></details>{selection.assessment.complete !== true && <p>仍有未覆盖或未查明的范围；所选测试全部通过也不会将这些缺口计为通过。</p>}</section>; })()}
            {waiting && <Alert type="warning" showIcon message="即将发送业务请求" description={`${turn!.tasks.some(t=>t.plan.action==='RUN_REGRESSION') ? '精准测试；' : `场景：${turn!.context.scenarioId || '未选择'}；`}环境：${turn!.context.environment || '未选择'}。${turn!.tasks.some(t=>t.plan.action==='RUN_REGRESSION') ? `版本：${turn!.context.baseCommitId?.slice(0,8)} → ${turn!.context.repository?.commitId.slice(0,8)}；目标版本需已部署到该环境。` : '本次执行使用已确认的场景版本。'}`} action={<Button type="primary" size="small" disabled={busy} onClick={() => command('execute', { taskId: turn!.tasks.find(t => ['RUN_SCENARIO','RUN_REGRESSION'].includes(t.plan.action) && t.state !== 'COMPLETED')?.id })}>执行测试</Button>} />}
            {turn && <section className="aw-task-summary" aria-label="本轮任务进度">
              <header><strong>{turn.state === 'READY' && turn.delivery ? (turn.delivery.state === 'COMPLETE' ? '设计已交付 · 未执行' : '编排结束 · 部分交付') : stateLabels[turn.state] || turn.state}</strong><span>{turn.delivery ? `${turn.delivery.reviewable} / ${turn.delivery.total} 项设计可审阅` : turn.tasks.length ? `${completedTasks} / ${turn.tasks.length} 项任务` : '尚未生成计划'}</span><Button type="link" size="small" onClick={() => openPanel('tasks')}>查看详情 <ArrowRightOutlined /></Button></header>
              <div className="aw-phase-track">{workspacePhases(turn).map(phase => <span key={phase} className={(turn.state === 'READY' ? 'COMPLETED' : turn.phase) === phase ? 'is-active' : ''}>{phaseLabels[phase]}</span>)}</div>
              <p>{activeTask?.plan.goal || (turn.state === 'READY' ? (turn.delivery ? '各项用例、执行前条件与未完成目标见产物详情；尚未执行。' : '本轮已完成，可以审阅结果或继续补充目标。') : turn.error || '正在准备本轮计划。')}</p>
              {['PAUSED', 'NEEDS_INPUT', 'WAITING_REVIEW'].includes(turn.state) && <Button size="small" icon={<PlayCircleOutlined />} disabled={busy || session?.archived} onClick={() => command('resume')}>继续任务</Button>}
            </section>}
            {(currentFlow || !!session?.artifacts.length) && <div className="aw-output-links" aria-label="会话产物">
              {testDesign && <Button icon={<FileTextOutlined />} onClick={() => openPanel('flow')}>查看本轮测试设计 · {(testDesign.data.testItems as unknown[]).length} 项</Button>}
              {!testDesign && currentFlow && <Button icon={<FileTextOutlined />} onClick={() => openPanel('flow')}>查看{caseViewLabel} · {currentFlow.nodes.length} 个调用</Button>}
              {!!session?.artifacts.length && <Button icon={<FolderOpenOutlined />} onClick={() => openPanel('tasks')}>查看产物与证据 · {session.artifacts.length}</Button>}
            </div>}
            <div ref={messagesEnd} />
          </div></div>
          <div className="aw-composer"><div className="aw-composer-inner">
            {error && <Alert type="error" showIcon message={error} closable onClose={() => setError('')} />}
            {pollError && <Alert type="warning" showIcon message="任务状态暂未同步" description={pollError} />}
            {skillsError && <Alert type="error" message={skillsError} />}
            {models?.length === 0 && skillRequiresModel(selectedSkill) && !(working || waiting) && <div className="aw-model-hint">尚未配置可用模型。会话仍会保存，<button type="button" onClick={() => navigate('/admin')}>配置模型</button>后可继续任务。</div>}
            <div className="aw-files">{documents.map((d, i) => <Tag key={`${d.name}-${i}`} closable={!locked} onClose={() => setDocuments(items => items.filter((_, j) => j !== i))}><FileTextOutlined /> {d.name}</Tag>)}</div>
            <TaskComposer tasks={capabilityOptions(skills)} value={input} onChange={setInput} disabled={locked || loading} onSend={send} task={builtinTask} onTaskChange={setBuiltinTask}
              contextSummary={hasContext ? <button type="button" className="aw-context-chip" disabled={locked} title={describeContext(context)} onClick={openContext}><FolderOpenOutlined /> {describeContext(context)}</button> : null}
              actions={<><input ref={fileInput} type="file" multiple hidden accept={PLANNING_FILE_ACCEPT} onChange={e => { const files = Array.from(e.target.files || []); e.target.value = ''; void upload(files); }} />
                <Button type="text" icon={<PaperClipOutlined />} loading={uploading} disabled={locked || documents.length >= 6} onClick={() => fileInput.current?.click()}>上传文件</Button>
                <Button type="text" icon={<SettingOutlined />} disabled={locked || loading} onClick={openContext}>任务上下文</Button></>}
              sendAction={working || waiting ? <Button icon={<PauseOutlined />} disabled={busy} onClick={() => command('pause')}>暂停后续任务</Button> : <Button type="primary" icon={<SendOutlined />} disabled={!canSend} loading={busy} onClick={send}>发送</Button>} />
            {taskRequirement && <div className="aw-task-requirement" role="status"><span>{taskRequirement}</span><button type="button" disabled={locked} onClick={openContext}>补充上下文 <ArrowRightOutlined /></button></div>}
            <p className="aw-upload-hint">PDF、DOCX、Markdown、TXT、JSON、YAML、CSV、XML · 最多 6 个，每个 5 MB · 参考文件随消息保存</p>
          </div></div>
        </section>
      </div>
    </main>
    <DetailPage title="任务与产物" open={panelOpen} onClose={closePanel}>{inspector}</DetailPage>
    <Drawer title="会话历史" open={historyOpen} onClose={() => setHistoryOpen(false)} placement="left" width={300}>{historyPanel}</Drawer>
    <Modal title="任务上下文" open={contextOpen} onCancel={() => { setContext(contextBeforeEdit.current); setContextOpen(false); }} onOk={() => setContextOpen(false)} okText="使用此上下文" width={800}>
      <p className="aw-muted">仓库提供代码分析范围；关联对象决定本次是在新建、演进、验证还是诊断。上下文在发送消息时保存。</p>
      {builtinTask && <p className="aw-context-task">@{labelFor(builtinTask)}{taskRequirement && <span> · {taskRequirement}</span>}</p>}
      <ProjectScopeFields repositoryLabel="仓库" value={context.repository || emptyContextScope()} withVersion disabled={locked}
        baseCommitId={context.baseCommitId} onBaseCommitChange={selectedSkill?.execution.requiredContext.includes('baseCommit') ? baseCommitId => setContext(c => ({...c, baseCommitId})) : undefined}
        onChange={repository => setContext(c => ({ ...c, reviewTarget: null, repository: repository.repositoryKey ? repository : null,
          baseCommitId: repository.repositoryKey === c.repository?.repositoryKey && repository.branch === c.repository?.branch && JSON.stringify(repository.modulePaths) === JSON.stringify(c.repository?.modulePaths) ? c.baseCommitId : undefined }))} />
      {builtinTask === 'REVIEW_CODE' && <><ReviewTargetFields scope={context.repository} value={context.reviewTarget} disabled={locked} onChange={reviewTarget=>setContext(c=>({...c,reviewTarget}))}/><label>模型<Select aria-label="审查模型" allowClear style={{width:'100%'}} value={context.model || undefined} placeholder="使用默认可用模型" options={(models || []).map(m=>({value:m.name,label:`${m.name} · ${m.modelId}`}))} onChange={model=>setContext(c=>({...c,model}))}/></label></>}
      {builtinTask !== 'REVIEW_CODE' && <div className="aw-context-fields">
        {!selectedSkill?.execution.allowedActions.includes('RUN_REGRESSION') && <><label>已有链路<Select aria-label="已有链路" allowClear showSearch optionFilterProp="label" value={context.flowId ? `${context.flowId}:${context.flowRevision}` : undefined} placeholder="新建链路可留空" options={flows.map(f => ({ value: `${f.definition.flowId}:${f.definition.revision}`, label: `${f.definition.name} · v${f.definition.revision} · ${f.status === 'CONFIRMED' ? '已确认' : '草稿'}` }))} onChange={value => { const selected = flows.find(f => `${f.definition.flowId}:${f.definition.revision}` === value); setContext(c => ({ ...c, flowId: selected?.definition.flowId, flowRevision: selected?.definition.revision, scenarioId: null, runId: null, testPointId: null })); }} /></label>
        <label>基础测试点<Select aria-label="基础测试点" allowClear value={context.testPointId || undefined} placeholder="生成测试覆盖时选择" options={(flows.find(f => f.definition.flowId === context.flowId && f.definition.revision === context.flowRevision)?.definition.testPoints || currentFlow?.testPoints || []).map(p => ({ value: p.id, label: p.title }))} onChange={testPointId => setContext(c => ({ ...c, testPointId }))} /></label></>}
        <label>执行环境<Input aria-label="执行环境" value={context.environment} maxLength={100} onChange={e => setContext(c => ({ ...c, environment: e.target.value }))} placeholder="例如 test" /></label>
        {!selectedSkill?.execution.allowedActions.includes('RUN_REGRESSION') && <><label>运行版本<Select aria-label="测试场景" allowClear showSearch optionFilterProp="label" value={context.scenarioId || undefined} placeholder="运行现有测试时选择" options={scenarios.filter(s => !context.flowId || s.flowId === context.flowId && s.flowRevision === context.flowRevision).map(s => ({ value: s.id, label: `${s.testPointId} · v${s.flowRevision} · ${s.id.slice(0, 8)}` }))} onChange={scenarioId => setContext(c => ({ ...c, scenarioId }))} /></label>
        <label>运行记录<Select aria-label="运行记录" allowClear showSearch optionFilterProp="label" value={context.runId || undefined} placeholder="观察或诊断时选择" options={runs.filter(r => !context.scenarioId || r.scenarioId === context.scenarioId).map(r => ({ value: r.id, label: `${r.verdict} · ${new Date(r.createdAt).toLocaleString('zh-CN')} · ${r.id.slice(0, 8)}` }))} onChange={runId => setContext(c => ({ ...c, runId }))} /></label>
        <label>模型<Select aria-label="工作台模型" allowClear value={context.model || undefined} placeholder="使用默认可用模型" options={(models || []).map(m => ({ value: m.name, label: `${m.name} · ${m.modelId}` }))} onChange={model => setContext(c => ({ ...c, model }))} /></label></>}
      </div>}
      {!contextReady(context) && <Alert type="warning" message="请选择完整的分支与提交后再发送任务。" />}
    </Modal>
    <Modal title="重命名会话" open={rename !== null} onCancel={() => setRename(null)} onOk={() => { command('rename', { title: rename || '新会话' }); setRename(null); }}><Input aria-label="会话名称" value={rename || ''} maxLength={160} onChange={e => setRename(e.target.value)} /></Modal>
    <Modal title={memoryDraft?.replaces ? '纠正长期记忆' : '保存长期记忆'} open={!!memoryDraft} onCancel={() => setMemoryDraft(null)} confirmLoading={busy} onOk={() => void perform(async () => { if (!session || !memoryDraft) return; await agentWorkspace.remember(session.id, memoryDraft); setMemories(await agentWorkspace.memories(session.id, true)); setMemoryDraft(null); message.success('已保存，后续同范围任务可引用'); })}>
      <p className="aw-muted">检查结论与适用范围。项目通用仅用于明确的长期规则；源码事实保留版本范围。修订后旧记忆停止引用并保留记录。</p><Select aria-label="记忆适用范围" value={memoryDraft?.scope || 'VERSION'} disabled={!!memoryDraft?.replaces} options={[{ value: 'VERSION', label: '当前版本与链路' }, { value: 'PROJECT', label: '项目通用规则' }]} onChange={scope => setMemoryDraft(m => m ? { ...m, scope } : null)} /><Input.TextArea aria-label="长期记忆内容" value={memoryDraft?.content || ''} maxLength={2000} rows={6} onChange={e => setMemoryDraft(m => m ? { ...m, content: e.target.value } : null)} />
    </Modal>
  </div>;
}


function ValidationReport({ data }: { data: Record<string, unknown> }) {
  const issues = Array.isArray(data.issues) ? data.issues as { code: string; path: string; message: string }[] : [];
  return <div><p>{String(data.message || '静态检查结果')}</p>
    {!!issues.length && <ul>{issues.map((issue, index) => <li key={`${issue.path}:${index}`}><code>{issue.path}</code>：{issue.message}</li>)}</ul>}
  </div>;
}
