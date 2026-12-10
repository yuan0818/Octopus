type Dependency = { id: string; kind: string; role: string; resource: string; condition: string; explanation: string; responsePaths: string[]; evidenceIds: string[] };
type Entry = { callId: string; dependencyId: string; kind: string; role: string; resource: string; state: string; reason: string; checkIds: string[] };
type Read = { action: string; targets: string[]; result?: unknown };
const roles: Record<string, string> = {SOURCE_OF_TRUTH:'业务数据来源',CACHE:'缓存',LOCK:'锁',RATE_LIMIT:'限流',MESSAGE:'消息',GRAPH:'图数据',SEARCH:'搜索',AUXILIARY:'辅助存储'};
const decisions: Record<string, string> = {COVERED:'已配置检查',NOT_APPLICABLE:'当前分支不适用',GAP:'未覆盖'};
export default function StorageVerificationEvidence({reads}:{reads: Read[]}) {
  return <>
    {reads.filter(r=>r.action==='ASSESS_STORAGE').map((r,i)=>{
      const review=r.result as {operationRef:string;state:string;explanation:string;dependencies:Dependency[]};
      return <details key={`storage-${i}`} open><summary>源码识别的存储 · {review.operationRef} · {review.state==='COMPLETE'?'评估已完成':'仍有待查范围'}</summary>
        <p>{review.explanation}</p>{!review.dependencies.length&&<p>在已说明的源码范围内未识别到需要验证的存储依赖。</p>}
        {review.dependencies.map(d=><details key={d.id}><summary>{roles[d.role]||d.role} · {d.kind} · {d.resource}</summary><p>{d.explanation}</p><p>适用条件：{d.condition}</p><p>响应字段：{d.responsePaths.join('、')||'按状态或行为检查'}</p><p>源码依据：{d.evidenceIds.join('、')}</p></details>)}
      </details>;
    })}
    {reads.filter(r=>r.action==='CHECK_STORAGE_COVERAGE').map((r,i)=>{
      const report=r.result as {complete:boolean;entries:Entry[]};
      return <details key={`storage-coverage-${i}`} open><summary>存储遗漏检查 · {r.targets.join('、')} · {report.complete?'已配置检查或明确排除':'存在缺口'}</summary>
        <p>这是执行前的计划检查，不代表已经查询存储或业务验证通过。</p>
        <table><thead><tr><th>调用</th><th>存储职责</th><th>资源</th><th>决策</th><th>依据</th><th>检查项</th></tr></thead><tbody>{report.entries.map((e,n)=><tr key={n} style={e.state==='GAP'?{color:'var(--oct-error-text)',background:'var(--oct-error-bg)'}:undefined}><td>{e.callId}</td><td>{roles[e.role]||e.role} / {e.kind}</td><td>{e.resource}</td><td>{decisions[e.state]||e.state}</td><td>{e.reason}</td><td>{e.checkIds.join('、')||'—'}</td></tr>)}</tbody></table>
      </details>;
    })}
  </>;
}
