import {useEffect,useState} from 'react';
import {Alert,Button,Empty,Space,Table,Tag} from 'antd';
import {caseLibrary,type CaseSuggestion} from '../../api/caseLibrary';
import {errorText} from './workbenchModel';
export default function CaseSuggestions({active,onOpen}:{active:boolean;onOpen:(task:CaseSuggestion)=>void}){
 const [rows,setRows]=useState<CaseSuggestion[]>([]);const [error,setError]=useState('');const [loading,setLoading]=useState(false);const [refresh,setRefresh]=useState(0);
 useEffect(()=>{if(!active)return;let live=true;setLoading(true);void caseLibrary.suggestions().then(r=>{if(live){setRows(r);setError('');}}).catch(e=>{if(live)setError(errorText(e));}).finally(()=>{if(live)setLoading(false);});return()=>{live=false;};},[active,refresh]);
 return <section className="bt-panel bt-case-library"><div className="bt-case-toolbar"><div><h2>待采纳用例</h2><p className="bt-muted">比较新增与更新建议，采纳后保存到用例库。</p></div><Button onClick={()=>setRefresh(n=>n+1)}>刷新</Button></div>
  {error&&<Alert type="error" message={error}/>}<Table rowKey="taskId" loading={loading} dataSource={rows} locale={{emptyText:<Empty description="还没有生成建议，请从业务流程或 Agent 生成用例。"/>}} columns={[
   {title:'业务流程',dataIndex:'flowName'}, {title:'来源版本',render:(_,r)=>`v${r.flowRevision}`},
   {title:'状态',render:(_,r)=><Tag>{({READY:'生成完成',NEEDS_INPUT:'部分待补充',FAILED:'生成失败',RUNNING:'生成中',QUEUED:'排队中',CANCELLED:'已取消'} as Record<string,string>)[r.state]||r.state}</Tag>},
   {title:'候选',render:(_,r)=><Space><span>{r.pending} 个待审阅</span>{!!r.duplicates&&<span className="bt-muted">{r.duplicates} 个已入库</span>}</Space>},
   {title:'生成时间',render:(_,r)=>new Date(r.createdAt).toLocaleString()}, {title:'操作',render:(_,r)=><Button onClick={()=>onOpen(r)}>审阅建议</Button>},
  ]}/></section>;
}
