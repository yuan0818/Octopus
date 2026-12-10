import type { ReactNode } from 'react';
import { verificationSummary, observationLabel, type VerificationCheck } from './verificationSummaryModel';

export default function VerificationSummary({ assertion, technicalActions }: { assertion: VerificationCheck; technicalActions?: ReactNode }) {
  const summary = verificationSummary(assertion);
  if (!summary) return <span>{JSON.stringify(assertion.expected) ?? '—'}</span>;
  return <div className="bt-verification-summary">
    <strong>{summary.title}</strong><p>{summary.expectation}</p>{summary.scope && <p className="bt-muted">{summary.scope}</p>}
    <p className="bt-muted">{observationLabel(assertion.expected)}</p>
    {!!summary.rules.length && <details><summary>比较规则（{summary.rules.length}）</summary><ul>{summary.rules.map((r, i) => <li key={i}>{r}</li>)}</ul></details>}
    <details className="bt-verification-technical"><summary>技术详情：查询、字段映射与类型规则</summary>
      <pre>{JSON.stringify(assertion.expected, null, 2)}</pre>{technicalActions}
    </details>
  </div>;
}
