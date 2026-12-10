import RequirementTracePanel from "./RequirementTracePanel";
import VerificationSummary from "./VerificationSummary";
import DetailPage from "../../components/DetailPage";
import {useEffect,useState,type ReactNode} from 'react';
import {Alert,Button,Collapse,Descriptions,Empty,Input,Select,Space,Spin,Table,Tag} from 'antd';
import {caseLibrary,type CaseDetail,type CaseEntry,type CasePage} from '../../api/caseLibrary';
import type {FlowRevision} from '../../api/businessTesting';
import {errorText,statusLabel} from './workbenchModel';
const categories=[['NORMAL','正常'],['NEGATIVE','异常'],['BOUNDARY','边界'],['ENUM','枚举'],['REQUIRED','必填'],['AUTH','权限'],['STATE','状态'],['IDEMPOTENT','幂等']];
const categoryLabel=(value:string)=>value==='BASELINE'?'正常':categories.find(c=>c[0]===value)?.[1]||value;
const value=(x:unknown)=>x===undefined?'—':JSON.stringify(x);
const checkLabels:Record<string,string>={STATUS_EQUALS:'HTTP 状态码',JSON_EQUALS:'字段值',JSON_EXISTS:'必需字段',SCHEMA_CONFORMS:'响应结构',CALL_COMPARE:'跨调用比较',JSON_NOT_EQUALS:'字段不等于',JSON_CONTAINS:'属性至少一项匹配',JSON_EQUALS_CONTEXT:'字段与上下文相等',JSON_CONTAINS_CONTEXT:'属性至少一项匹配上下文',STATE_EQUALS:'业务状态',DATASTORE_VERIFY:'数据校验',DATASTORE_RESPONSE:'完整响应一致性'};
const sourceLabels:Record<string,string>={literal:'固定值',environment:'环境变量',context:'前序步骤 / 上下文',secret:'密钥引用'};
const checkLabel=(kind:string)=>checkLabels[kind]||kind;
const runLabel=(run:{verdict:string;state:string})=>statusLabel(!run.verdict||run.verdict==='UNKNOWN'?run.state:run.verdict);
export default function CaseLibrary({active,refreshKey,params,updateQuery,onEdit,onResult,onGenerate,onFlows,createAction}:{active:boolean;refreshKey:number;params:URLSearchParams;updateQuery:(fn:(q:URLSearchParams)=>void)=>void;onEdit:(f:FlowRevision,pointId:string)=>void;onResult:(id:string)=>void;onGenerate:(row:CaseEntry)=>void;onFlows:()=>void;createAction:ReactNode}) {
 const [data,setData]=useState<CasePage>();const [loading,setLoading]=useState(false);const [error,setError]=useState('');const [reload,setReload]=useState(0);
 const [selected,setSelected]=useState<{flowId:string;pointId:string;revision:number}>();const [detail,setDetail]=useState<CaseDetail>();const [detailError,setDetailError]=useState('');
 const filters={search:params.get('caseSearch')||'',project:params.get('caseProject')||'',api:params.get('caseApi')||'',category:params.get('caseCategory')||'',status:params.get('caseStatus')||'',page:Number(params.get('casePage'))||1,size:20};
 const query=JSON.stringify(filters);
 const detailCalls=detail?.flow.definition.steps
  ? detail.flow.definition.steps.slice(0,detail.point.endAtStepRef?detail.flow.definition.steps.findIndex(s=>s.id===detail.point.endAtStepRef)+1:undefined).flatMap(s=>s.calls)
  : detail?.flow.definition.nodes||[];
 const environmentKeys=[...new Set(detailCalls.flatMap(c=>Object.values({...c.inputs,...detail?.point.inputOverrides[c.id]}).filter(b=>b.source==='environment').map(b=>typeof b.value==='string'?b.value:(b.value as {key?:string})?.key||'未填写引用')))];
 const change=(key:string,v:string)=>updateQuery(q=>{if(v)q.set(key,v);else q.delete(key);q.delete('casePage');});
 useEffect(()=>{if(!active)return;let live=true;setLoading(true);void caseLibrary.list(JSON.parse(query)).then(d=>{if(live){setData(d);setError('');}}).catch(e=>{if(live)setError(errorText(e));}).finally(()=>{if(live)setLoading(false);});return()=>{live=false;};},[active,query,reload,refreshKey]);
 useEffect(()=>{if(!selected){setDetail(undefined);return;}let live=true;setDetail(undefined);setDetailError('');void caseLibrary.detail(selected.flowId,selected.pointId,selected.revision).then(d=>{if(live)setDetail(d);}).catch(e=>{if(live)setDetailError(errorText(e));});return()=>{live=false;};},[selected]);
 return <section className="bt-panel bt-case-library">
  <div className="bt-case-toolbar"><div><h2>用例库</h2><p className="bt-muted">管理已采纳的用例，查看预期、版本和运行结果。</p></div><Space wrap><Button onClick={()=>setReload(r=>r+1)}>刷新</Button><Button onClick={onFlows}>业务流程</Button>{createAction}</Space></div>
  <div className="bt-case-filters">
   <Input.Search aria-label="搜索用例" placeholder="搜索用例、流程或 API" value={filters.search} onChange={e=>change('caseSearch',e.target.value)} allowClear/>
   <Select aria-label="筛选项目" placeholder="全部项目" allowClear value={filters.project||undefined} onChange={v=>change('caseProject',v||'')} options={data?.projects.map(p=>({value:p,label:p}))}/>
   <Select aria-label="筛选 API" placeholder="全部 API" allowClear showSearch optionFilterProp="label" value={filters.api||undefined} onChange={v=>change('caseApi',v||'')} options={data?.apis.map(p=>({value:p,label:p}))}/>
   <Select aria-label="筛选用例类型" placeholder="全部类型" allowClear value={filters.category||undefined} onChange={v=>change('caseCategory',v||'')} options={categories.map(([v,l])=>({value:v,label:l}))}/>
   <Select aria-label="筛选用例状态" placeholder="全部状态" allowClear value={filters.status||undefined} onChange={v=>change('caseStatus',v||'')} options={['DRAFT','CONFIRMED','REJECTED'].map(v=>({value:v,label:statusLabel(v)}))}/>
  </div>
  {error&&<Alert type="error" message={error} showIcon/>}
  <Table<CaseEntry> rowKey={r=>`${r.flowId}/${r.pointId}`} loading={loading} dataSource={data?.items||[]} locale={{emptyText:<Empty description="暂无符合条件的用例；采纳 Agent 建议后会保存到这里。"/>}} tableLayout="fixed" scroll={{x:1000}}
   pagination={{current:filters.page,pageSize:20,total:data?.total||0,showSizeChanger:false,onChange:p=>updateQuery(q=>q.set('casePage',String(p)))}}
   columns={[
    {title:'用例',width:250,render:(_,r)=><><Button type="link" className="bt-case-name" onClick={()=>setSelected({flowId:r.flowId,pointId:r.pointId,revision:r.flowRevision})}>{r.title}</Button><Tag className="bt-case-type" color={r.category==='NORMAL'?'green':'orange'}>{categoryLabel(r.category)}</Tag><div className="bt-muted">{r.flowName}</div>{!!r.summary?.environmentKeys.length&&<details className="bt-case-meta"><summary>环境参数（{r.summary.environmentKeys.length}）</summary>{r.summary.environmentKeys.map(k=><code key={k}>{k}</code>)}</details>}</>},
    {title:'测试范围',width:190,render:(_,r)=><><div>{r.projects.join('、')}</div>{r.summary&&<div className="bt-case-meta">{r.summary.stepCount} 步 · {r.summary.callCount} 次调用</div>}<details className="bt-case-meta"><summary>{r.apis.length} 个不同 API</summary>{r.apis.map(a=><div className="bt-case-api" key={a}>{a}</div>)}</details>{r.summary&&<div className="bt-muted">{r.summary.scope}</div>}</>},
    {title:'检查内容',width:170,render:(_,r)=>r.summary?<><div>{r.summary.assertionCount} 项断言</div><div className="bt-case-meta">{r.summary.statusCodes.length?'HTTP '+r.summary.statusCodes.join(' / '):'未定义响应状态码'}</div><div className="bt-muted">{r.summary.checkKinds.map(checkLabel).join(' · ')||'尚无其他检查'}</div></>:'—'},
    {title:'状态 / 版本',width:110,render:(_,r)=><>{statusLabel(r.status)}<div className="bt-muted">流程 v{r.flowRevision}</div></>},
    {title:'最近运行',width:150,render:(_,r)=>r.latestRun?<><Button type="link" onClick={()=>onResult(r.latestRun!.id)}>{runLabel(r.latestRun)}</Button><div className="bt-muted">{new Date(r.latestRun.createdAt).toLocaleString()}</div><div className="bt-muted">流程 v{r.latestRun.flowRevision}{r.latestRun.flowRevision!==r.flowRevision?' · 历史版本':''}</div></>:<><span>尚未运行</span><div className="bt-muted">{r.hasExecutionVersion?'已生成运行版本':'尚未生成运行版本'}</div></>},
    {title:'操作',width:130,render:(_,r)=><Space><Button size="small" onClick={()=>void caseLibrary.detail(r.flowId,r.pointId,r.flowRevision).then(d=>onEdit(d.flow,r.pointId)).catch(e=>setError(errorText(e)))}>编辑</Button><Button size="small" disabled={r.status!=='CONFIRMED'} onClick={()=>onGenerate(r)}>运行</Button></Space>},
   ]}/>
  <DetailPage title={detail?.point.title||'用例详情'} open={!!selected} width={960} onClose={()=>setSelected(undefined)} extra={detail&&<Button onClick={()=>{onEdit(detail.flow,detail.point.id);setSelected(undefined);}}>在流程中编辑</Button>}>
   {detailError?<Alert type="error" message={detailError}/>:!detail?<Spin/>:<>
    <Space wrap><Tag>{categoryLabel(detail.point.generatedFrom?.category||((Object.values(detail.point.assertions).flat().some(a=>a.kind==='STATUS_EQUALS'&&Number(a.expected)>=400))?'NEGATIVE':'NORMAL'))}</Tag><Tag>{statusLabel(detail.flow.status)}</Tag>
     <Select aria-label="查看用例历史版本" value={detail.flow.definition.revision} style={{minWidth:200}} onChange={revision=>setSelected(s=>s?{...s,revision}:s)} options={detail.versions.map(v=>({value:v.flowRevision,label:`流程 v${v.flowRevision} · ${statusLabel(v.status)}`}))}/></Space>
    <Descriptions style={{marginTop:20}} column={1} items={[{key:'flow',label:'业务流程',children:detail.flow.definition.name},{key:'pre',label:'前置条件',children:detail.point.generatedFrom?.preconditionNotes||'未单独填写前置说明；执行时使用所选环境配置。'},{key:'environment',label:'环境参数引用',children:environmentKeys.join('、')||'无'},{key:'context',label:'运行所需上下文',children:Object.keys(detail.flow.definition.initialContext).join('、')||'无额外上下文变量'}]}/>
    <RequirementTracePanel intent={detail.point.generatedFrom?.design?.intent} />
    {detail.warnings.map(w=><Alert key={w} type="warning" message={w}/>)}
    <Collapse style={{margin:'20px 0'}} items={detailCalls.map((call,index)=>({key:call.id,label:`${index+1}. ${call.label}`,children:<>
     <h4>输入</h4><Table size="small" pagination={false} dataSource={Object.entries({...call.inputs,...detail.point.inputOverrides[call.id]}).map(([name,b])=>({name,...b}))} rowKey="name" columns={[{title:'参数',dataIndex:'name'},{title:'取值来源',render:(_,r)=>sourceLabels[r.source]||r.source},{title:'值 / 引用',render:(_,r)=><code style={{overflowWrap:'anywhere'}}>{value(r.value)}</code>}]}/>
     <h4>预期断言</h4><Table size="small" pagination={false} rowKey="id" dataSource={detail.point.assertions[call.id]||[]} columns={[{title:'检查',render:(_,a)=>checkLabel(a.kind)},{title:'字段',dataIndex:'path'},{title:'预期',render:(_,a)=><VerificationSummary assertion={a}/>} ]}/>
    </>}))}/>
    {!!detail.sources.length&&<Collapse items={[{key:'source',label:`源码依据（${detail.sources.length}）`,children:detail.sources.map(s=><div key={s.id}><strong>{s.filePath}:{s.lineStart}–{s.lineEnd} · {s.commitId.slice(0,8)}</strong><pre style={{whiteSpace:'pre-wrap',overflowWrap:'anywhere'}}>{s.text}</pre></div>)}]}/>}
    <h3>运行版本与结果</h3><p className="bt-muted">每次运行使用固定的流程版本、输入和预期；历史结果不会随用例编辑改变。</p>
    <Table size="small" rowKey="scenarioId" dataSource={detail.executions} pagination={{pageSize:5}} columns={[{title:'流程版本',render:(_,r)=>`v${r.flowRevision}`},{title:'生成时间',render:(_,r)=>new Date(r.createdAt).toLocaleString()},{title:'快照',render:(_,r)=><code title={r.irHash}>{r.irHash.slice(0,12)}</code>},{title:'最近结果',render:(_,r)=>r.latestRun?<Button type="link" onClick={()=>onResult(r.latestRun!.id)}>{runLabel(r.latestRun)}</Button>:'尚未运行'}]}/>
   </>}
  </DetailPage>
 </section>;
}
