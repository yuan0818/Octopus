import { Button, Input } from 'antd';
import type { ResponsePlan } from './verificationSummaryModel';

export default function NullEquivalenceEditor({ value = [], onChange }: { value: ResponsePlan['nullEquivalences']; onChange: (rules: NonNullable<ResponsePlan['nullEquivalences']>) => void }) {
  const rules = value || [];
  return <section className="bt-param">
    <strong>允许省略空值的字段</strong>
    <p className="bt-muted">默认区分字段缺失和 null。仅为契约或序列化配置明确允许省略的字段添加规则；非空值、列表记录和其他字段仍严格比较。</p>
    {rules.map((rule, i) => <div className="bt-param" key={i}>
      <label>字段路径<Input aria-label={`空值兼容字段 ${i + 1}`} value={rule.path} placeholder="例如 $.data.repoConfigId" onChange={e => onChange(rules.map((r, n) => n === i ? { ...r, path: e.target.value } : r))}/></label>
      <label>允许省略的依据<Input aria-label={`空值兼容依据 ${i + 1}`} value={rule.reason} maxLength={500} placeholder="例如：契约规定此字段为空时可省略" onChange={e => onChange(rules.map((r, n) => n === i ? { ...r, reason: e.target.value } : r))}/></label>
      <Button danger onClick={() => onChange(rules.filter((_, n) => n !== i))}>移除此兼容规则</Button>
    </div>)}
    <Button disabled={rules.length >= 100} onClick={() => onChange([...rules, { path: '', reason: '' }])}>添加允许省略的字段</Button>
  </section>;
}
