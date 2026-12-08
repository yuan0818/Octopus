import { Alert, Tag } from 'antd';
import { ApiTestDesign } from './ApiTestDesign';

type Requirement = { id: string; title: string; state: string; properties: string[]; matchedCases: string[]; gaps: string[] };
type Decision = { flowId: string; revision: number; pointId: string; title: string; selected: boolean; reason: string; requirements: string[] };
type Change = { path: string; state: string; reason: string };
export default function PrecisionPreview({ data }: { data: Record<string, unknown> }) {
  const requirements = (data.requirements || []) as Requirement[];
  const decisions = (data.decisions || []) as Decision[];
  const changes = (data.changes || []) as Change[];
  const unknowns = (data.unknowns || []) as string[];
  return <section aria-label="精准测试覆盖评估">
    <Alert type="info" showIcon message="变更测试覆盖评估" description="以下为源码与测试设计的静态关联。执行结果单独汇总；尚未采集运行时的代码触达覆盖率。" />
    <p>{requirements.length} 项行为要求 · {requirements.filter(r => r.state === 'COVERED').length} 项可复用 · {requirements.filter(r => r.state === 'SUPPLEMENTED').length} 项已补齐 · {requirements.filter(r => r.state === 'GAP').length} 项需要补充</p>
    {requirements.map(r => <details key={r.id}><summary><Tag color={r.state === 'COVERED' ? 'green' : r.state === 'SUPPLEMENTED' ? 'blue' : 'orange'}>{r.state === 'COVERED' ? '已有用例匹配' : r.state === 'SUPPLEMENTED' ? '补充用例已确认' : r.state === 'GAP' ? '需补充用例' : '尚未判定'}</Tag>{r.id} · {r.title}</summary>
      <p>属性预期：{r.properties.length ? r.properties.join('、') : '尚无可执行的属性预期'}</p>
      {!!r.matchedCases.length && <p>匹配用例：{r.matchedCases.join('、')}</p>}{!!r.gaps.length && <ul>{r.gaps.map((g, i) => <li key={i}>{g}</li>)}</ul>}
    </details>)}
    {!!decisions.length && <details><summary>选例依据 · 纳入 {decisions.filter(d => d.selected).length} / 排除 {decisions.filter(d => !d.selected).length}</summary><ul>{decisions.map(d => <li key={`${d.flowId}@${d.revision}#${d.pointId}`}><strong>{d.selected ? '纳入' : '排除'} · {d.title} · v{d.revision}</strong><p>{d.reason}</p></li>)}</ul></details>}
    {!!changes.length && <details><summary>变更文件与设计关联 · {changes.length}</summary><ul>{changes.map(c => <li key={c.path}><code>{c.path}</code><p>{c.reason}</p></li>)}</ul></details>}
    {Array.isArray(data.remainingRequirements) && data.remainingRequirements.length > 0 && <p>仍未补齐的行为要求：{data.remainingRequirements.join('、')}</p>}
    {!!unknowns.length && <details open><summary>未查明的范围 · {unknowns.length}</summary><ul>{unknowns.map((u, i) => <li key={i}>{u}</li>)}</ul></details>}
    {Array.isArray(data.comparison) && data.comparison.length > 0 && <details><summary>基线源码对比记录 · {data.comparison.length}</summary>{data.comparison.map((entry: { source?: { id: string; filePath: string; commitId: string; lineStart: number; lineEnd: number; text: string }; path?: string }, i: number) => <details key={entry.source?.id || i}><summary>{entry.source ? `${entry.source.filePath} · ${entry.source.commitId.slice(0,8)} · L${entry.source.lineStart}–${entry.source.lineEnd}` : `${entry.path} · 未完成读取`}</summary>{entry.source && <pre>{entry.source.text}</pre>}</details>)}</details>}
    {!!data.design && <details><summary>源码依据与完整测试设计</summary><ApiTestDesign data={data.design as Record<string, unknown>} /></details>}
  </section>;
}
