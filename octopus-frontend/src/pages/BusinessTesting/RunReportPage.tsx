import RequirementTracePanel from "./RequirementTracePanel";
import type { RequirementReport } from "../../api/requirements";
import VerificationReport from "./VerificationReport";
import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { Alert, Button, Descriptions, Space, Spin, Table, Tag, Typography } from 'antd';
import { ArrowLeftOutlined, ReloadOutlined } from '@ant-design/icons';
import { businessTesting as api, type Run, type Scenario, type FlowRevision } from '../../api/businessTesting';
import AgentEntry from '../AgentWorkspace/AgentEntry';
import RequestEvidence, { CaptureNotice, type ExecutionSample, type CheckEvidence } from './RequestEvidence';
import DatastoreQueryEvidence from './DatastoreQueryEvidence';
import { errorText, scenarioIR, statusLabel, refOf, download } from './workbenchModel';
import { formatHttpBody } from './runReportModel';
import './workbench.css';
import './run-report.css';

type Report = { requirements?: RequirementReport; samples?: ExecutionSample[]; executionComplete?: boolean; cleanupStatus?: string; gatePassed?: boolean; calls?: {callId:string;status:string;cleanup:boolean;dispatch?:string;response?:string;assertions?:string}[] };
const labels: Record<string,string> = {STATUS_EQUALS:'HTTP 状态码',JSON_EQUALS:'字段相等',JSON_EQUALS_CONTEXT:'字段与上下文相等',JSON_CONTAINS:'所选属性至少一项等于预期值',JSON_CONTAINS_CONTEXT:'所选属性至少一项等于上下文值',JSON_EXISTS:'字段存在',SCHEMA_CONFORMS:'响应契约',OUTPUT:'输出提取',STATE:'业务状态',CALL_COMPARE:'跨调用比较',DATASTORE_RESPONSE:'完整响应一致性',RESPONSE_DIFF:'响应字段差异',SQL:'数据库检查',REDIS:'Redis 检查',KAFKA:'Kafka 检查'};
const statuses: Record<string,string> = {PASS:'通过',FAIL:'未通过',ERROR:'检查异常',BLOCKED:'前序失败，未派发',NOT_RUN:'未执行',NOT_APPLICABLE:'不适用',UNKNOWN:'结果未知'};
const value = (v: unknown) => JSON.stringify(v === undefined ? null : v, null, 2);
function Checks({ checks }: { checks?: CheckEvidence[] }) {
  if (!checks?.length) return <Alert type="info" showIcon message="此记录未保存检查点原始值；重新运行后可查看。" />;
  return <Table<CheckEvidence> className="run-checks" pagination={false} rowKey={(row,index)=>`${row.id}:${index}`} rowClassName={row=>row.result==='FAIL'?'bt-check-difference':''} tableLayout="fixed" scroll={{x:850}} dataSource={checks} columns={[
    {title:'检查点 / 规则',width:210,render:(_,row)=><><strong>{labels[row.kind]||row.kind}</strong><div>{row.id}</div><code>{row.path||'HTTP 状态码'}</code></>},
    {title:'预期值 / 约束',render:(_,row)=><>{row.expectedSource === 'API_RESPONSE' && <p><Tag color="blue">本次 API 响应</Tag><code>{row.expectedPath || row.expectedContextKey}</code></p>}<pre>{value(row.expected)}</pre>{row.expectedSource === 'DATASTORE' ? <p className="bt-muted">预期由本轮全部存储读取组装；实际值来自本次 API 响应</p> : !!row.observationAttempt && <p className="bt-muted">基于第 {row.observationAttempt} 次查询结果</p>}</>},
    {title:'所选路径的实际值',render:(_,row)=>row.actualPresent?<pre>{value(row.actual)}</pre>:<span className="bt-muted">未取得值（缺失或未观察到）</span>},
    {title:'检查结果',width:180,render:(_,row)=><><Tag color={row.result==='PASS'?'green':'red'}>{statuses[row.result]||row.result}</Tag>{row.detail&&<p>{row.detail}</p>}{row.valueCapture&&<p className="bt-muted">{row.valueCapture==='TRUNCATED'?'预期或实际值超过采集上限，已截断':'运行证据总量已达上限，部分值未保存'}</p>}</>},
  ]}/>;
}

export default function RunReportPage() {
  const { runId = '' } = useParams();
  const [run,setRun]=useState<Run>(); const [scenarios,setScenarios]=useState<Scenario[]>([]); const [flows,setFlows]=useState<FlowRevision[]>([]);
  const [error,setError]=useState(''); const [reload,setReload]=useState(0); const [loading,setLoading]=useState(true);
  useEffect(()=>{let active=true;let timer:ReturnType<typeof setTimeout>;setLoading(true);setRun(undefined);setError('');
    const fetchRun=async()=>{try{const next=await api.runDetail(runId);if(!active)return;setRun(next);setError('');if(['RUNNING','QUEUED'].includes(next.state))timer=setTimeout(fetchRun,2000);}catch(e){if(active)setError(errorText(e));}finally{if(active)setLoading(false);}};
    void fetchRun();void Promise.all([api.scenarios(),api.flows()]).then(([s,f])=>{if(active){setScenarios(s);setFlows(f);}}).catch(e=>{if(active)setError(errorText(e));});
    return()=>{active=false;clearTimeout(timer);};},[runId,reload]);
  const scenario=scenarios.find(s=>s.id===run?.scenarioId);
  const flow=flows.find(f=>f.definition.flowId===scenario?.flowId&&f.definition.revision===scenario?.flowRevision)?.definition;
  const point=flow?.testPoints.find(p=>p.id===scenario?.testPointId);
  let report:Report={}; let reportInvalid=false; try {report=JSON.parse(run?.reportJson||'{}');}catch{reportInvalid=true;}
  const ir=scenario?scenarioIR(scenario):undefined;
  const samples=report.samples||[];
  const callIds=[...new Set([...(ir?.steps||[]).map(s=>s.id),...(ir?.cleanup||[]).map(s=>s.call.id),...(report.calls||[]).map(c=>c.callId),...samples.filter(s=>s.label.startsWith('step:')).map(s=>s.label.slice(5))])];
  const checks=samples.flatMap(s=>s.checks||[]).filter(c=>c.kind!=='RESPONSE_DIFF'&&c.kind!=='NULL_EQUIVALENT');
  const callTitle=(id:string)=>{const call=ir?.steps.find(s=>s.id===id)||ir?.cleanup?.find(c=>c.call.id===id)?.call;const operation=ir?.operations.find(o=>refOf(o)===call?.operationRef);return operation?`${operation.method} ${operation.path}`:flow?.nodes.find(n=>n.id===id)?.label||id;};
  return <main className="run-report-page">
    <header className="run-report-heading"><Link to="/business-testing/results"><Button icon={<ArrowLeftOutlined/>}>返回测试结果</Button></Link><h1>业务测试报告</h1><Space wrap><Button icon={<ReloadOutlined/>} onClick={()=>setReload(x=>x+1)}>刷新</Button>{run&&<Button onClick={()=>download(`report-${run.id}.json`,JSON.stringify({...run,report},null,2))}>下载完整报告</Button>}</Space></header>
    {error&&<Alert type="error" showIcon message={error}/>}
    {loading&&!run?<Spin/>:run&&<>
      <section className={`bt-report-summary ${run.verdict.toLowerCase()}`}><div><h2>{statusLabel(['RUNNING','QUEUED'].includes(run.state)?run.state:run.verdict)}</h2><p>{flow?.name||'业务测试'} · {point?.title||scenario?.testPointId}</p></div><div className="run-report-totals"><strong>{callIds.length} 次调用</strong><span>{checks.length ? `${checks.length} 项检查 · ${checks.filter(c=>c.result==='PASS').length} 项通过` : '尚无检查点采集记录'}</span></div></section>
      <Descriptions column={{xs:1,sm:2,lg:3}} items={[{key:'run',label:'运行编号',children:<code>{run.id}</code>},{key:'version',label:'流程版本',children:scenario?`v${scenario.flowRevision}`:'加载中'},{key:'time',label:'开始时间',children:new Date(run.createdAt).toLocaleString()},{key:'state',label:'执行状态',children:statusLabel(run.state)}]}/>
      <Space wrap className="run-report-actions"><AgentEntry context={{runId:run.id,scenarioId:run.scenarioId}} task="DIAGNOSE_RUN" goal="请结合请求、响应和检查点证据诊断本次运行。" label="交给 Agent 诊断"/>{['RUNNING','QUEUED'].includes(run.state)&&<Button danger onClick={()=>void api.cancel(run.id).then(()=>setReload(x=>x+1)).catch(e=>setError(errorText(e)))}>取消本次执行</Button>}</Space>
      {run.error&&<Alert type="warning" message={run.error}/>}
      {reportInvalid&&<Alert type="error" showIcon message="报告内容无法解析，请下载完整报告排查。"/>}
      {report.executionComplete===false&&<Alert type="warning" showIcon message="部分必要请求尚未收到 HTTP 响应；派发与传输情况见各调用记录。"/>}
      {report.cleanupStatus&&report.cleanupStatus!=='NOT_REQUIRED'&&<Alert type={report.gatePassed?'success':'warning'} message={`清理结果：${report.cleanupStatus} · 门禁${report.gatePassed?'通过':'未通过'}`}/>}
      {!!samples.length&&!samples.some(s=>s.response)&&<Alert type="info" showIcon message="历史报告未采集响应或检查点原始值，重新运行后可查看完整证据。"/>}
      <RequirementTracePanel intent={point?.generatedFrom?.design?.intent} report={report.requirements} />
      <nav className="run-request-index" aria-label="请求目录">{callIds.map((id,index)=><a key={id} href={`#request-${id}`}>{index+1}. {callTitle(id)}</a>)}</nav>
      {callIds.map((id,index)=>{const entries=samples.filter(s=>s.label.split(':')[1]===id);const http=entries.filter(s=>s.label===`step:${id}`);const result=report.calls?.find(c=>c.callId===id);return <section id={`request-${id}`} key={id} className="run-request-card">
        <header><h2>{index+1}. {callTitle(id)}</h2>{result&&<Tag color={result.status==='PASS'?'green':result.status==='FAIL'?'red':'orange'}>{statuses[result.status]||result.status}</Tag>}</header>
        {result?.dispatch && <p className="bt-muted">{({DISPATCHED:'已派发',BLOCKED:'依赖阻断',NOT_DISPATCHED:'未派发',UNKNOWN:'派发状态未知'} as Record<string,string>)[result.dispatch] || result.dispatch} · {({RECEIVED:'已收到响应',NOT_RECEIVED:'未收到响应',TRANSPORT_ERROR:'传输失败',UNKNOWN:'响应状态未知'} as Record<string,string>)[result.response || 'UNKNOWN']} · 断言 {result.assertions || 'UNKNOWN'}</p>}
        {!http.length?<Alert type="info" message="此调用尚未发出，没有实际 request / response。"/>:http.map((sample,attempt)=><article key={attempt} className="run-attempt">
          <div className="run-attempt-heading"><strong>{http.length>1?`第 ${attempt+1} 次请求`:'HTTP 调用'}</strong><Tag color={sample.success&&!sample.checks?.some(c=>c.result!=='PASS')?'green':'red'}>{sample.checks?.some(c=>c.result!=='PASS')?'检查未通过':sample.success?'通过':'未通过'}</Tag><span>{sample.elapsed} ms</span></div>
          <div className="run-http-pair"><div><h3>Request</h3><RequestEvidence request={sample.request}/></div><div><h3>Response</h3>{sample.response?<section className="bt-request-evidence" aria-label="实际响应详情">
            {sample.response.captureStatus==='UNAVAILABLE'&&<Alert type="warning" message="未收到完整 HTTP 响应，以下为采集到的错误信息。"/>}
            <div className="bt-request-heading"><strong>HTTP {sample.response.status}</strong>{sample.response.redacted&&<Tag>敏感值已脱敏</Tag>}<Typography.Text copyable={{text:`${sample.response.status}\n${sample.response.headers||''}\n\n${sample.response.body||''}`}}>复制响应文本</Typography.Text></div>
            <h4>响应头</h4><pre>{sample.response.headers||'无响应头'}</pre><h4>响应体 · {sample.response.bodyBytes||0} 字节{sample.response.bodyEncoding==='base64'?' · Base64':''}</h4><CaptureNotice evidence={sample.response} subject="响应体"/>{sample.response.body?<pre>{formatHttpBody(sample.response)}</pre>:<p className="bt-muted">{sample.response.bodyBytes?'未采集':'（空响应体）'}</p>}
          </section>:<Alert type="info" message="本次运行未保存响应，请重新运行后查看。"/>}</div></div>
          <h3>检查点明细</h3><Checks checks={sample.checks}/>{sample.failure&&<Alert type="error" message={sample.failure}/>}</article>)}
        {entries.filter(s=>!s.label.startsWith('step:')&&s.checks?.length).map((s,i)=><section key={`${s.label}:${i}`}><h3>{s.label.startsWith('verify:')?'数据检查':'跨调用检查'}</h3>{s.checks?.some(c=>['SQL','REDIS','KAFKA','DATASTORE_RESPONSE','RESPONSE_DIFF'].includes(c.kind))?<><VerificationReport checks={s.checks} assertions={ir?.steps.find(step=>step.id===id)?.assertions}/><DatastoreQueryEvidence trace={s.datastore}/></>:<Checks checks={s.checks}/>}</section>)}
        <details className="run-phases"><summary>执行阶段（{entries.length}）</summary><Table size="small" pagination={false} rowKey={(s,i)=>`${s.label}:${i}`} dataSource={entries} columns={[{title:'阶段',dataIndex:'label'},{title:'结果',render:(_,s)=>s.success?'通过':'未通过'},{title:'结果码',dataIndex:'responseCode'},{title:'耗时',render:(_,s)=>`${s.elapsed} ms`},{title:'说明',dataIndex:'failure'}]}/></details>
      </section>})}
    </>}
  </main>;
}
