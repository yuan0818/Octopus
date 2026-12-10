import { useState } from 'react';
import { Alert, Button, Input, Modal } from 'antd';
import VerificationSummary from './VerificationSummary';
import VerificationObservationEditor from './VerificationObservationEditor';
import NullEquivalenceEditor from './NullEquivalenceEditor';
import type { ResponsePlan as Plan, VerificationCheck as Check } from './verificationSummaryModel';

export default function FullResponseCard({assertion,onSave,onRemove}:{assertion:Check;onSave:(value:unknown)=>void;onRemove:()=>void}) {
  const plan=assertion.expected as Plan;
  const [editing,setEditing]=useState(false), [text,setText]=useState(''), [error,setError]=useState('');
  return <section className="bt-param">
    <VerificationSummary assertion={assertion} technicalActions={<><VerificationObservationEditor value={plan} onChange={patch=>onSave({...plan,...patch})}/><NullEquivalenceEditor value={plan.nullEquivalences} onChange={nullEquivalences=>onSave({...plan,nullEquivalences})}/><Button onClick={()=>{setText(JSON.stringify(plan,null,2));setError('');setEditing(true);}}>编辑技术配置</Button></>}/>
    <Button danger onClick={onRemove}>移除此检查</Button>
    <Modal title="完整响应映射" open={editing} onCancel={()=>setEditing(false)} width={850} onOk={()=>{
      try {const next=JSON.parse(text);if(!Array.isArray(next.reads)||!Array.isArray(next.arrays)||!Array.isArray(next.times)||!Object.prototype.hasOwnProperty.call(next,'expected'))throw Error('需要 reads、expected、arrays、times');onSave(next);setEditing(false);}
      catch(e){setError(e instanceof Error?e.message:'JSON 无效');}
    }}><p>保存后由服务器校验查询范围、字段映射和完整契约覆盖。</p>{error&&<Alert type="error" message={error}/>}<Input.TextArea value={text} onChange={e=>setText(e.target.value)} rows={22}/></Modal>
  </section>;
}
