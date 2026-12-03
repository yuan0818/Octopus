import { Alert, Collapse, Space, Tag } from 'antd';
import { CheckCircleOutlined, CloseCircleOutlined } from '@ant-design/icons';
import type { RequirementCheck, ReviewResponse } from '../../types';
import { severityColor } from '../../theme';

export default function ReviewReport({ report }: { report: ReviewResponse }) {
  const checks = report.requirementChecks || []; const issues = report.issues || [];
  const renderCheck = (check: RequirementCheck) => <article className="rv-finding" key={check.requirementId}>
    <header><span>{check.passed ? <CheckCircleOutlined /> : <CloseCircleOutlined />}</span><strong>{check.requirementTitle}</strong><Tag>{check.confidence}</Tag></header>
    <p>{check.detail}</p>{check.highlightedCode && <pre className="code-block">{check.highlightedCode}</pre>}
    <div className="rv-references">{check.codeReferences?.map((ref, i) => <code key={i}>{ref}</code>)}</div>
    {check.suggestion && <p className="rv-suggestion">建议：{check.suggestion}</p>}
  </article>;
  return <div className="rv-report">
    <div className="rv-report-summary">
      <div><span>审查模式</span><strong>{report.reviewMode === 'RISK_BASED' ? '链路风险审查' : '需求一致性审查'}</strong></div>
      <div><span>发现的问题</span><strong>{issues.length}<small> 项</small></strong></div>
      <div><span>最高风险</span><strong><Tag color={severityColor[report.summary.highestSeverity]}>{report.summary.highestSeverity || '未标注'}</Tag></strong></div>
      <div><span>分析范围</span><strong>{report.involvedClasses}<small> 类 / </small>{report.totalMethods}<small> 方法</small></strong></div>
    </div>
    {report.reviewMode !== 'RISK_BASED' && <Alert type={report.summary.failed || report.summary.uncertain ? 'warning' : 'success'} showIcon
      message={`需求检查：通过 ${report.summary.passed} / ${report.summary.totalRequirements} · 未通过 ${report.summary.failed} · 待确认 ${report.summary.uncertain}`} />}
    {report.truncated && <Alert type="warning" showIcon message="代码上下文已截断，结论只覆盖本次实际分析到的范围。" />}
    {!!checks.length && <Collapse ghost defaultActiveKey={['checks']} items={[{ key: 'checks', label: `需求检查 · ${checks.length}`, children: checks.map(renderCheck) }]} />}
    {issues.length > 0 ? <div className="rv-findings">{issues.map((issue, index) => <article className="rv-finding" key={index}>
      <header><span className="rv-issue-index">{String(index + 1).padStart(2, '0')}</span><Space wrap><Tag color={severityColor[issue.severity]}>{issue.severity}</Tag><Tag>{issue.category}</Tag></Space></header>
      <p>{issue.description}</p>{issue.highlightedCode && <pre className="code-block">{issue.highlightedCode}</pre>}
      <div className="rv-references">{issue.codeReferences?.map((ref, i) => <code key={i}>{ref}</code>)}</div>
      {issue.suggestion && <p className="rv-suggestion">建议：{issue.suggestion}</p>}
    </article>)}</div> : <p className="rv-muted">本次未报告代码问题。结论受所选入口、代码版本和可用上下文限制。</p>}
  </div>;
}
