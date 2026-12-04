import type { ContractRow } from '../pages/AgentWorkspace/apiDocumentationModel';
import './contract-table.css';

export default function ContractTable({ rows, label }: { rows: ContractRow[]; label: string }) {
  return <div className="api-contract-table"><table aria-label={label}>
    <thead><tr><th>参数 / 字段</th><th>必要性</th><th>类型 / 格式</th><th>长度 / 范围</th><th>类型约束</th><th>默认值</th><th>说明</th></tr></thead>
    <tbody>{rows.map((row,index) => <tr key={`${row.name}:${index}`}>
      <th scope="row"><code>{row.name}</code></th><td>{row.necessity}</td><td><code>{row.type}</code></td><td>{row.bounds}</td>
      <td>{row.rules.length ? row.rules.map((rule,i) => <div key={i}>{rule}</div>) : '未声明'}
        {!!row.declarations.length && <details><summary>校验声明</summary>{row.declarations.map((value,i) => <div key={i}><code>{value}</code></div>)}</details>}
      </td><td><code>{row.defaultValue}</code></td><td>{row.description || '—'}</td>
    </tr>)}</tbody>
  </table></div>;
}
