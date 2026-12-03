import DetailPage from "../../components/DetailPage";
import {caseLibrary,type CaseComparison} from "../../api/caseLibrary";
import { useLocation } from "react-router-dom";
import { useCallback, useEffect, useMemo, useState } from "react";
import { Alert, App, Button, Collapse, Descriptions, Empty, Radio, Space, Table, Tag, Timeline, Tooltip } from "antd";
import { caseGeneration, type Flow, type FlowRevision, type GenerationCandidate, type GenerationTaskView, type IntentDetail } from "../../api/businessTesting";
import { budgetText, CONCLUSION_LABELS, END_REASONS, groupCandidates, isTerminal, PHASE_LABELS, selectionIssues } from "./caseGenerationModel";

type Decision = "DEFECT" | "SOURCE_WRONG";
const errorText = (error: unknown, fallback: string) => (error as { response?: { data?: { message?: string } } }).response?.data?.message || fallback;

/**
 * 三角色用例生成（Planner → Operator → Observer）。替换原“生成用例候选”抽屉：
 * 探测默认关闭；开启时只能选择已授权的隔离环境；观测只作为证据与问题，不会改写预期。
 */
export default function CaseGenerationPanel({ flow, saved, onAdopted }: { flow: Flow; saved: FlowRevision | null; pointId: string; onAdopted: (saved: FlowRevision,pointId?:string) => void }) {
  const { message } = App.useApp();
  const location = useLocation();
  const linkedTask = new URLSearchParams(location.search).get("caseTaskId");
  const [open, setOpen] = useState(false);
  const [task, setTask] = useState<GenerationTaskView | null>(null);
  const [comparisonReload,setComparisonReload]=useState(0);
  const [comparison,setComparison]=useState<CaseComparison>();
  const [comparisonError,setComparisonError]=useState("");
  useEffect(()=>{setComparison(undefined);setComparisonError("");if(!task || !["READY","NEEDS_INPUT"].includes(task.state))return;let live=true;void caseLibrary.compare(task.id).then(c=>{if(live)setComparison(c);}).catch(e=>{if(live)setComparisonError(errorText(e,"读取用例库失败"));});return()=>{live=false;};},[task?.id,task?.state,flow.revision,comparisonReload]);
  const [busy, setBusy] = useState(false);
  const [selected, setSelected] = useState<string[]>([]);
  const [decisions, setDecisions] = useState<Record<string, Decision>>({});
  const [details, setDetails] = useState<Record<string, IntentDetail>>({});
  const confirmed = !!flow.steps && saved?.status === "CONFIRMED" && JSON.stringify(saved.definition) === JSON.stringify(flow);
  useEffect(() => { setSelected([]); setDecisions({}); setDetails({}); }, [task?.id]);
  useEffect(() => { setDetails({}); }, [task?.round]);
  useEffect(() => {
    if (!linkedTask) return;
    let alive = true;
    void caseGeneration.get(linkedTask).then(next => {
      if (!alive) return;
      if (next.flowId !== flow.flowId || next.flowRevision !== flow.revision) throw new Error("候选所属流程版本与当前流程不同");
      setTask(next); setOpen(true);
    }).catch(error => { if (alive) message.error(errorText(error, "无法读取所选用例候选，请检查流程版本")); });
    return () => { alive = false; };
  }, [linkedTask, flow.flowId, flow.revision, message]);

  useEffect(() => {
    if (!open) return;
    let alive = true;
    void caseGeneration.recent(flow.flowId).then(list => {
      const matching = list.filter(t => t.flowRevision === flow.revision);
      const active = matching.find(t => !isTerminal(t.state)) || matching[0];
      if (alive && active && !linkedTask) void caseGeneration.get(active.id).then(v => { if (alive) setTask(v); });
    }).catch(() => undefined);
    return () => { alive = false; };
  }, [open, flow.flowId, flow.revision, linkedTask]);

  // 任务进行中时轮询进度
  useEffect(() => {
    if (!task || isTerminal(task.state)) return;
    const timer = setInterval(() => { void caseGeneration.get(task.id).then(setTask).catch(() => undefined); }, 2000);
    return () => clearInterval(timer);
  }, [task]);

  const loadDetail = useCallback(async (intentId: string) => {
    if (!task || details[intentId]) return;
    try { const d = await caseGeneration.intent(task.id, intentId); setDetails(prev => ({ ...prev, [intentId]: d })); }
    catch (error) { message.error(errorText(error, "读取候选详情失败")); }
  }, [task, details, message]);

  const apply = async () => {
    if (!task || !saved || saved.hash !== task.flowHash) { message.error("流程已改变，请基于重新确认的版本生成候选"); return; }
    const issues = selectionIssues(task, selected, decisions);
    if (issues.length) { message.error(issues.join("；")); return; }
    setBusy(true);
    try {
      if(!comparison || !comparison.compatible)throw new Error("请先刷新建议，确认业务流程版本一致");
      const result=await caseLibrary.adopt(task.id,{targetRevision:comparison.targetRevision,expectedHash:comparison.expectedHash,intentIds:selected,decisions});
      onAdopted(result.flow,result.pointIds[0]);setOpen(false);
      message.success(`已入库：新增 ${result.added} 个、更新 ${result.updated} 个，跳过重复 ${result.skipped} 个。用例已保存为草稿。`);
    } catch (error) { message.error(errorText(error, "应用候选失败")); }
    finally { setBusy(false); }
  };

  const groups = useMemo(() => groupCandidates(task?.candidates ?? []), [task]);
  const running = !!task && !isTerminal(task.state);

  return <>
    <Button disabled={!confirmed} title={confirmed ? undefined : "先保存并确认当前流程"} onClick={() => setOpen(true)}>查看生成建议</Button>
    <DetailPage title="用例建议" open={open} width={1040} onClose={() => setOpen(false)}
      extra={<Space>
        {running && <Button danger onClick={() => task && void caseGeneration.cancel(task.id).then(setTask)}>取消任务</Button>}
        {task?.state === "FAILED" && task.errorCode !== "TASK_TIMEOUT" && <Button onClick={() => void caseGeneration.resume(task.id).then(setTask)}>从检查点继续</Button>}
        <Button loading={busy} disabled={!task || !isTerminal(task.state) || !selected.length} onClick={()=>{if(!task)return;setBusy(true);void caseGeneration.reject(task.id,selected).then(t=>{setTask(t);setSelected([]);setComparisonReload(x=>x+1);message.success("已拒绝选中建议");}).catch(e=>message.error(errorText(e,"拒绝失败"))).finally(()=>setBusy(false));}}>拒绝选中</Button>
        <Button type="primary" loading={busy} disabled={!task || !comparison?.compatible || !selected.length || task.candidates.some(c=>selected.includes(c.intentId)&&c.status!=="READY_FOR_REVIEW"&&!(c.group==="CONTRADICTED"&&decisions[c.intentId]==="DEFECT"))} onClick={() => void apply()}>采纳并入库</Button>
      </Space>}>
      <Alert type="info" showIcon message="正常、异常与边界用例" description="基于源码和已确认流程生成。展开用例核对预期与证据，采纳后保存为库内草稿；更新已有用例时保留历史版本。" />
      {!task && <Empty description="尚无生成建议，请点击「生成正常与异常用例」。" />}
      {task && <TaskProgress task={task} />}
      {comparisonError&&<Alert type="error" message={comparisonError}/>}
      {comparison && !comparison.compatible&&<Alert type="warning" message="业务流程已变更，请基于当前版本重新生成用例。"/>}
      {task && isTerminal(task.state) && <>
        {!!task.candidates.length && <p>已生成 {task.candidates.length} 个候选，可审阅 {task.summary.ready} 个，待补充 {task.summary.blocked} 个。{task.probeMode === "OFF" && "尚未执行接口。"}</p>}
        {!!(task.warnings.length + task.questions.length) && <Collapse items={[{ key: "coverage", label: "覆盖说明与待确认事项", children: <>
          {task.warnings.map(w => <Alert key={w} type="warning" message={w} style={{ marginBottom: 8 }} />)}
          {task.questions.map(q => <Alert key={q} type="info" message={"待确认：" + q} style={{ marginBottom: 8 }} />)}
        </> }]} />}
        {groups.length === 0 && <Empty description="没有候选" />}
        {groups.map(g => <section key={g.key} style={{ marginTop: 16 }}>
          <h4><Tag color={g.color}>{g.title}</Tag> {g.items.length} 个</h4>
          <p className="bt-muted">{g.hint}</p>
          <Table<GenerationCandidate> rowKey="intentId" size="small" dataSource={g.items} pagination={g.items.length > 10 ? { pageSize: 10 } : false}
            rowSelection={{ selectedRowKeys: selected.filter(id => g.items.some(c => c.intentId === id)), getCheckboxProps: c => ({ disabled: c.group === "SIDE_EFFECT_UNKNOWN" || ["DUPLICATE","CONFLICT","REJECTED"].includes(comparison?.items.find(m=>m.intentId===c.intentId)?.action||"") }),
              onChange: keys => setSelected(prev => [...prev.filter(id => !g.items.some(c => c.intentId === id)), ...keys.map(String)]) }}
            expandable={{ onExpand: (expanded, c) => { if (expanded) void loadDetail(c.intentId); }, expandedRowRender: c => <IntentDetailView detail={details[c.intentId]} /> }}
            columns={[
              { title:"入库方式",width:115,render:(_,c)=>{const m=comparison?.items.find(x=>x.intentId===c.intentId);return <><Tag color={m?.action==="UPDATE"?"blue":m?.action==="NEW"?"green":"default"}>{m?({NEW:"新增",UPDATE:"更新已有",DUPLICATE:"已入库",CONFLICT:"需确认",REJECTED:"已拒绝"}[m.action]):"比对中"}</Tag>{m?.action==="UPDATE"&&<div className="bt-muted">{m.title}</div>}</>;} },
              { title: "用例", render: (_, c) => <><Tag color={c.category === "NORMAL" || c.category === "BASELINE" ? "green" : "orange"}>{({ NORMAL: "正常", BASELINE: "正常基线", NEGATIVE: "异常", BOUNDARY: "边界", AUTH: "权限异常", STATE: "状态", REQUIRED: "必填校验", ENUM: "枚举" } as Record<string,string>)[c.category] || c.category}</Tag><strong>{c.title}</strong>
                <div>{c.point.endAtStepRef ? `执行至 ${c.point.endAtStepRef}` : "完整流程"}</div></> },
              { title: "观察", width: 150, render: (_, c) => <>{c.conclusion ? <Tag>{CONCLUSION_LABELS[c.conclusion] ?? c.conclusion}</Tag> : null}
                {c.skippedReason && <div className="bt-muted">{c.skippedReason}</div>}</> },
              { title: "原因 / 审阅事项", render: (_, c) => c.reasons.join("；") || "核对数据和独立业务预期" },
              ...(g.key === "CONTRADICTED" ? [{ title: "判断", width: 210, render: (_: unknown, c: GenerationCandidate) =>
                <Radio.Group size="small" value={decisions[c.intentId]} onChange={e => setDecisions(prev => ({ ...prev, [c.intentId]: e.target.value as Decision }))}>
                  <Tooltip title="保留原预期加入草稿，并标记为生成阶段发现的疑似缺陷"><Radio.Button value="DEFECT">缺陷</Radio.Button></Tooltip>
                  <Tooltip title="不应用；先修正契约或业务规则再重新生成"><Radio.Button value="SOURCE_WRONG">依据错误</Radio.Button></Tooltip>
                </Radio.Group> }] : []),
            ]} />
        </section>)}
      </>}
    </DetailPage>
  </>;
}

function TaskProgress({ task }: { task: GenerationTaskView }) {
  const terminal = isTerminal(task.state);
  return <Collapse style={{ margin: "16px 0" }} defaultActiveKey={terminal ? [] : ["progress"]} items={[{
    key: "progress",
    label: <Space wrap>
      <Tag color={task.state === "FAILED" ? "red" : task.state === "NEEDS_INPUT" ? "orange" : terminal ? "green" : "processing"}>{({ QUEUED: "等待生成", RUNNING: "正在生成", CANCEL_REQUESTED: "正在取消", READY: "生成完成", NEEDS_INPUT: "已生成，部分待补充", FAILED: "生成失败", CANCELLED: "已取消" } as Record<string,string>)[task.state] || task.state}</Tag>
      {task.phase && <span>{PHASE_LABELS[task.phase] ?? task.phase}</span>}
      {task.summary.suspectedDefects > 0 && <Tag color="red">疑似缺陷 {task.summary.suspectedDefects}</Tag>}
      {task.summary.sideEffectUnknown > 0 && <Tag color="volcano">副作用未知 {task.summary.sideEffectUnknown}</Tag>}
    </Space>,
    children: <>
      <p className="bt-muted">{budgetText(task)}{task.endReason && ` · ${END_REASONS[task.endReason] ?? task.endReason}`}</p>
      {task.error && <Alert type="error" message={task.error} style={{ marginBottom: 8 }} />}
      <Descriptions size="small" column={3} items={[
        { key: "probe", label: "探测", children: task.probeMode === "ON" ? task.probeEnvironment : "关闭" },
        { key: "ready", label: "可审阅", children: task.summary.ready },
        { key: "blocked", label: "待处理", children: task.summary.blocked },
      ]} />
      <Timeline style={{ marginTop: 12 }} items={task.events.slice(-12).map(e => ({ children: `第 ${e.round} 轮 · ${e.message}` }))} />
    </>,
  }]} />;
}

function IntentDetailView({ detail }: { detail?: IntentDetail }) {
  if (!detail) return <span className="bt-muted">加载中…</span>;
  return <Space direction="vertical" style={{ width: "100%" }}>
    {detail.intent.rationale && <div><strong>规划理由：</strong>{detail.intent.rationale}</div>}
    {detail.intent.preconditionNotes && <div><strong>前置条件：</strong>{detail.intent.preconditionNotes}</div>}
    {!!detail.sources?.length && <Collapse items={[{key:"sources",label:`源码依据（${detail.sources.length}）`,children:detail.sources.map(s=><div key={s.id}><strong>{s.filePath.split("/").slice(-2).join("/")}:{s.lineStart}–{s.lineEnd} · {s.commitId.slice(0,8)}</strong><pre style={{whiteSpace:"pre-wrap",overflowWrap:"anywhere"}}>{s.text}</pre></div>)}]} />}
    <Table size="small" pagination={false} rowKey={e => e.callId + "/" + e.assertion.id} dataSource={detail.intent.expectations}
      columns={[
        { title: "预期", render: (_, e) => `${e.callId} · ${e.assertion.kind}${e.assertion.path ? " " + e.assertion.path : ""}` },
        { title: "期望值", render: (_, e) => e.sourceType === "MISSING" ? <span className="bt-muted">缺少依据{e.proposed != null ? `（建议 ${JSON.stringify(e.proposed)}）` : ""}</span> : JSON.stringify(e.assertion.expected) },
        { title: "来源", render: (_, e) => <Tag>{e.sourceType}</Tag> },
      ]} />
    {detail.rounds.map(r => <section key={r.round}>
      <h5>第 {r.round} 轮{r.carried ? "（沿用上一轮）" : ""}</h5>
      {r.candidate && !r.candidate.staticResult.ok && <Alert type="warning" message={"静态校验：" + r.candidate.staticResult.errors.join("；")} />}
      {r.skippedReason && <div className="bt-muted">未探测：{r.skippedReason}</div>}
      {r.probe && <div className="bt-muted">探测 {r.probe.id.slice(0, 8)} · {r.probe.state} · 环境 {r.probe.environment}#{r.probe.environmentRevision} · 命名空间 {r.probe.namespace}
        {r.probe.cleanupStatus ? ` · 清理 ${r.probe.cleanupStatus}` : ""}{r.probe.error ? ` · ${r.probe.error}` : ""}</div>}
      {r.observation && <>
        <div><Tag>{CONCLUSION_LABELS[r.observation.conclusion] ?? r.observation.conclusion}</Tag></div>
        {r.observation.evidence.length > 0 && <Table size="small" pagination={false} rowKey={(row) => row.callId + "/" + row.assertionId}
          dataSource={r.observation.evidence.flatMap(c => c.assertions.map(a => ({ ...a, callId: c.callId, httpStatus: c.httpStatus })))}
          columns={[
            { title: "调用", dataIndex: "callId" },
            { title: "断言", render: (_, a) => `${a.assertionId}${a.path ? " " + a.path : ""}` },
            { title: "预期", render: (_, a) => JSON.stringify(a.expected) },
            { title: "实际（已脱敏）", render: (_, a) => a.actual ?? "—" },
            { title: "分类", dataIndex: "classification" },
          ]} />}
        {r.observation.feedback.length > 0 && <ul>{r.observation.feedback.map(f =>
          <li key={f.feedbackId}><Tag color={f.route === "PLANNER" ? "blue" : "orange"}>{f.route === "PLANNER" ? "交给 Planner" : "需要人工"}</Tag>{f.message}
            {f.callId ? ` · ${f.callId}` : ""}{f.assertionId ? `/${f.assertionId}` : ""}{f.httpStatus ? ` · HTTP ${f.httpStatus}` : ""}{f.platformCode ? ` · ${f.platformCode}` : ""}</li>)}</ul>}
      </>}
    </section>)}
  </Space>;
}
