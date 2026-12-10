import { Input, InputNumber, Switch } from 'antd';
import type { VerificationObservation } from '../../api/verification';

export default function VerificationObservationEditor({ value, onChange }: { value: VerificationObservation; onChange: (patch: Partial<VerificationObservation>) => void }) {
  if (value.kind === 'KAFKA') return <label>等待新消息（秒） <InputNumber min={1} max={30} precision={0} value={value.timeoutMillis / 1000} onChange={n => onChange({ timeoutMillis: (n || 5) * 1000 })}/></label>;
  const retry = value.retry;
  return <section className="bt-param">
    <label><Switch checked={!!retry} onChange={enabled => onChange({ retry: enabled ? { maxAttempts: 3, intervalMillis: 250, reason: '' } : null })}/> 等待异步数据同步</label>
    {!retry ? <p className="bt-muted">只读取一轮，立即报告比较结果。</p> : <>
      <p className="bt-muted">每轮批量读取并比较全部字段；匹配即停止。只重读存储，不重复调用接口。</p>
      <div className="bt-form-grid">
        <label>最多读取轮数（含首次）<InputNumber min={2} max={100} precision={0} value={retry.maxAttempts} onChange={n => onChange({ retry: { ...retry, maxAttempts: n || 2 } })}/></label>
        <label>重试间隔（毫秒）<InputNumber min={100} max={5000} precision={0} value={retry.intervalMillis} onChange={n => onChange({ retry: { ...retry, intervalMillis: n || 100 } })}/></label>
        <label>总等待上限（秒）<InputNumber min={1} max={30} precision={0} value={value.timeoutMillis / 1000} onChange={n => onChange({ timeoutMillis: (n || 5) * 1000 })}/></label>
      </div>
      <label>等待原因（必填）<Input value={retry.reason} maxLength={500} placeholder="例如：订单通过消息异步更新缓存" onChange={e => onChange({ retry: { ...retry, reason: e.target.value } })}/></label>
    </>}
  </section>;
}
