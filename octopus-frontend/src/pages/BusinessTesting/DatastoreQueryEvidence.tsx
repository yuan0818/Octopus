import { Alert, Tag, Typography } from 'antd';
import { CaptureNotice, type HttpRequestEvidence } from './RequestEvidence';
import { formatHttpBody } from './runReportModel';

export type DatastoreTrace = {
  attemptCount: number;
  omittedAttempts: number;
  checkIds?: string[];
  attempts: { startedAt?: string; elapsedMillis?: number; status: string; errorType?: string;
    resultPresent: boolean; query?: HttpRequestEvidence; result?: HttpRequestEvidence }[];
};

export default function DatastoreQueryEvidence({ trace }: { trace?: DatastoreTrace }) {
  if (!trace) return <p className="bt-muted">此历史记录未保存完整查询与结果，重新运行后可查看。</p>;
  return <details className="run-phases"><summary>查询与完整结果 · {trace.attemptCount} 次观测</summary>
    {!!trace.checkIds && trace.checkIds.length > 1 && <p>本组 {trace.checkIds.length} 项字段检查共享每轮读取结果；只有同一轮全部满足才通过。检查项：{trace.checkIds.join('、')}</p>}
    {!!trace.omittedAttempts && <Alert type="warning" message={`观测次数超过采集上限，另有 ${trace.omittedAttempts} 次未保存。`}/>}
    {!trace.attemptCount && <Alert type="info" message="查询尚未发出，请检查连接或计划配置。"/>}
    {trace.attempts.map((attempt,index)=><section key={index} aria-label={`查询观测 ${index+1}`}>
      <h4>第 {index+1} 次 · {attempt.startedAt || '时间未采集'} · {attempt.elapsedMillis ?? '—'} ms</h4>
      {attempt.status !== 'RETURNED' && <Alert type="warning" message={`查询或采集未完成：${attempt.status}${attempt.errorType ? ` (${attempt.errorType})` : ''}`}/>}
      <div className="run-http-pair">{(['query','result'] as const).map(key=>{const item=attempt[key];const label=key==='query'?'查询':'查询结果';return <section key={key} className="bt-request-evidence">
        <div className="bt-request-heading"><strong>{label}</strong>{item?.redacted&&<Tag>敏感值已脱敏</Tag>}{item?.body&&<Typography.Text copyable={{text:item.body}}>复制{label}</Typography.Text>}</div>
        {item?<><CaptureNotice evidence={item} subject={label}/>{item.body!==null&&item.body!==undefined?<pre>{formatHttpBody(item)}</pre>:<p>未保存内容</p>}</>:<p>{key==='result'&&!attempt.resultPresent?'未取得结果':'未采集'}</p>}
      </section>;})}</div>
    </section>)}
  </details>;
}
