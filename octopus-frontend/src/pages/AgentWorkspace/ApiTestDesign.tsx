interface TestItem {
  id: string; title: string; category: string; preconditions: string[]; steps: string[];
  expected: string[]; evidenceIds: string[]; automation: string; missing: string[];
  gaps?: { kind: string; description: string }[];
}
interface Evidence { id: string; filePath: string; lineStart: number; lineEnd: number; truncated: boolean; text: string }
const categories: Record<string, string> = { NORMAL: '正常', ERROR: '异常', BOUNDARY: '边界', STATE: '状态', SECURITY: '安全' };
const levels: Record<string, string> = { API: 'API 测试', INTEGRATION: '集成测试', UNIT: '单元测试', MANUAL: '人工核验' };
const gapLabels: Record<string, string> = { SOURCE_CONTINUATION: '源码待续查', PRE_EXECUTION: '执行前核验', BUSINESS_DECISION: '业务待确认', EXTERNAL_UNAVAILABLE: '外部信息不可访问', TOOL_UNSUPPORTED: '工具暂不支持', BUDGET_EXHAUSTED: '探索预算已用完', OPTIONAL: '可选增强' };
export function ApiTestDesign({ data }: { data: Record<string, unknown> }) {
  const items = data.testItems as TestItem[];
  const sources = (data.sources || []) as Evidence[];
  const questions = (data.questions || []) as string[];
  const reads = (data.reads || []) as { action: string; targets: string[]; sourceCount: number }[];
  return <div className="aw-test-design">
    <p>{data.state === 'ANALYZING' ? '取证记录已保存，测试设计尚未完成' : `${items.length} 项测试设计 · 待审阅 · 尚未执行`}</p>
    {items.map(item => <details key={item.id}>
      <summary><strong>{item.id} · {item.title}</strong> · {categories[item.category] || item.category} · {levels[item.automation] || item.automation}</summary>
      {([['前置条件', item.preconditions], ['测试步骤', item.steps], ['预期结果', item.expected], ['待补条件', item.gaps == null ? item.missing : []]] as [string, string[]][]).map(([label, values]) => !!values.length && <div key={label}><h4>{label}</h4><ol>{values.map((value, index) => <li key={index}>{value}</li>)}</ol></div>)}
      {!!item.gaps?.length && <ul>{item.gaps.map((gap, index) => <li key={index}><strong>{gapLabels[gap.kind] || gap.kind}</strong>：{gap.description}</li>)}</ul>}
      <h4>源码依据</h4>
      {item.evidenceIds.map(id => sources.find(source => source.id === id)).filter((s): s is Evidence => !!s).map(s => <details key={s.id}><summary>{s.filePath}:{s.lineStart}–{s.lineEnd}{s.truncated ? '（部分内容）' : ''}</summary><pre>{s.text}</pre></details>)}
    </details>)}
    {!!questions.length && <div><h4>覆盖缺口与待确认</h4><ul>{questions.map((q, index) => <li key={index}>{q}</li>)}</ul></div>}
    <details><summary>取证过程 · {reads.length} 次查询 · {sources.length} 份源码证据</summary><ol>{reads.map((read, index) => <li key={index}>{read.action === 'READ_API' ? '接口契约' : read.action === 'SEARCH_FILES' ? '检索文件' : '实现文件'}：{read.targets.join('、')}</li>)}</ol></details>
  </div>;
}
