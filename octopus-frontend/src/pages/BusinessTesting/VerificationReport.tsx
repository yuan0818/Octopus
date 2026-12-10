import { Alert, Table, Tag } from 'antd';
import type { CheckEvidence } from './RequestEvidence';
import type { VerificationCheck } from './verificationSummaryModel';
import { verificationSummary, verificationResultLabel, differenceLabel, checkValue, expectedPresent } from './verificationSummaryModel';

export default function VerificationReport({ checks, assertions = [] }: { checks: CheckEvidence[]; assertions?: VerificationCheck[] }) {
  const roots = checks.filter(c => c.kind !== 'RESPONSE_DIFF' && c.kind !== 'NULL_EQUIVALENT');
  const differences = checks.filter(c => c.kind === 'RESPONSE_DIFF');
  return <div>{roots.map((check, index) => {
    const assertion = assertions.find(a => a.id === check.id);
    const summary = assertion && verificationSummary(assertion);
    const full = check.kind === 'DATASTORE_RESPONSE';
    const responseExpected = check.expectedSource === 'API_RESPONSE';
    const diffs = differences.filter(d => d.id.startsWith(check.id + ':diff:'));
    const equivalents = checks.filter(d => d.kind === 'NULL_EQUIVALENT' && d.id.startsWith(check.id + ':equivalence:'));
    const observed = full ? diffs : [check];
    return <section className="bt-verification-result" key={`${check.id}:${index}`}>
      <h4>{summary?.title || (full ? '接口完整内容一致性' : check.kind === 'SQL' ? '数据库检查' : check.kind === 'REDIS' ? '缓存检查' : '消息检查')} <Tag color={check.result === 'PASS' ? 'green' : check.result === 'FAIL' ? 'red' : 'orange'}>{verificationResultLabel(check.result)}</Tag></h4>
      {summary && <p>{summary.expectation}</p>}
      {check.result === 'ERROR' && <Alert type="warning" message="未能完成数据检查；连接、配置或观察范围存在问题，不能据此判断业务正确。"/>}
      {full && check.result === 'PASS' && <p>{equivalents.length ? '本次接口返回与存储数据按已声明的兼容规则比较通过。' : '本次接口返回与存储数据一致。'}</p>}
      {!!equivalents.length && <Alert type="info" message={`本次有 ${equivalents.length} 个字段按空值省略规则视为等价`} description={<ul>{equivalents.map(row => <li key={row.id}><code>{row.path}</code>：接口{checkValue(row.actual, row.actualPresent)}；存储{checkValue(row.expected, expectedPresent(row))}。依据：{row.detail}</li>)}</ul>}/>}
      {!!observed.length && <Table size="small" pagination={false} rowKey="id" dataSource={observed} tableLayout="fixed" rowClassName={row => row.result === 'FAIL' ? 'bt-check-difference' : ''} columns={[
        { title: '检查字段', render: (_, row) => row.path || '内容' },
        { title: full || responseExpected ? '接口返回' : '实际值', render: (_, row) => <pre>{checkValue(responseExpected ? row.expected : row.actual, responseExpected ? expectedPresent(row) : row.actualPresent, row.valueCapture)}</pre> },
        { title: full || responseExpected ? '存储数据' : '预期', render: (_, row) => <pre>{checkValue(responseExpected ? row.actual : row.expected, responseExpected ? row.actualPresent : expectedPresent(row), row.valueCapture)}</pre> },
        ...(full ? [{ title: '差异', render: (_: unknown, row: CheckEvidence) => <Tag color="red" className="bt-difference-label">{differenceLabel(row.detail)}</Tag> }] : []),
      ]}/>}
      {check.valueCapture && <p className="bt-muted">部分原始值未完整采集，详见技术详情。</p>}
      <details className="bt-verification-technical"><summary>检查技术详情</summary><pre>{JSON.stringify({ check, differences: diffs, equivalences: equivalents }, null, 2)}</pre></details>
    </section>;
  })}{!roots.length && <><Alert type="warning" message="缺少本次数据校验的总体判定，请查看原始差异记录。"/><details><summary>原始差异记录</summary><pre>{JSON.stringify(differences, null, 2)}</pre></details></>}</div>;
}
