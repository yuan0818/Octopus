import { useState } from 'react';
import { Alert, Button, Input, Modal } from 'antd';
import type { VerificationPlan } from '../../api/verification';

type Check = { id: string; kind: string; expected: unknown };
type Plan = { reads: (Pick<VerificationPlan,'kind'|'connection'|'sql'|'redis'> & {id:string})[]; expected: unknown;
  arrays: {path:string;keys:string[];ordered:boolean}[]; times: {path:string;kind:string;precision?:string;zone?:string}[]; timeoutMillis:number };
export default function FullResponseCard({assertion,onSave,onRemove}:{assertion:Check;onSave:(value:unknown)=>void;onRemove:()=>void}) {
  const plan=assertion.expected as Plan;
  const [editing,setEditing]=useState(false), [text,setText]=useState(''), [error,setError]=useState('');
  return <section className="bt-param"><strong>完整响应与存储一致</strong>
    <p>比较全部对象键、null 与缺失、数组元素及时间；每轮批量读取后统一判定。</p>
    {(plan.reads || []).map(r=><p key={r.id}>{r.id} · {r.connection.connectionId} · {r.sql?`${r.sql.table}：${r.sql.columns.join('、')}`:`${r.redis?.command} ${r.redis?.keyPrefix}`}</p>)}
    {(plan.arrays || []).map(a=><p key={a.path}>{a.path}：{a.keys.length?`按 ${a.keys.join(' + ')} 关联`:'逐项比较'}{a.ordered?'，检查顺序':'，忽略顺序'}</p>)}
    <details><summary>查看完整字段映射与时间规则</summary><pre>{JSON.stringify(plan,null,2)}</pre></details>
    <Button onClick={()=>{setText(JSON.stringify(plan,null,2));setError('');setEditing(true);}}>编辑映射</Button><Button danger onClick={onRemove}>移除</Button>
    <Modal title="完整响应映射" open={editing} onCancel={()=>setEditing(false)} width={850} onOk={()=>{
      try {const next=JSON.parse(text);if(!Array.isArray(next.reads)||!Array.isArray(next.arrays)||!Array.isArray(next.times)||!Object.prototype.hasOwnProperty.call(next,'expected'))throw Error('需要 reads、expected、arrays、times');onSave(next);setEditing(false);}
      catch(e){setError(e instanceof Error?e.message:'JSON 无效');}
    }}><p>保存后由服务器校验查询范围、字段映射和完整契约覆盖。</p>{error&&<Alert type="error" message={error}/>}<Input.TextArea value={text} onChange={e=>setText(e.target.value)} rows={22}/></Modal>
  </section>;
}
