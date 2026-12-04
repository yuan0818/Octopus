import { useState } from 'react';
import ContractTable from '../../components/ContractTable';
import { Alert, Button, Space, Tag } from 'antd';
import { businessTesting, type ApiDocumentationSnapshot } from '../../api/businessTesting';
import { errorText } from '../BusinessTesting/workbenchModel';
import { object, operationDocument, requestContract, responseContract } from './apiDocumentationModel';

function download(name: string, value: unknown) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(value, null, 2)], { type: 'application/json' }));
  const link = document.createElement('a'); link.href = url; link.download = `${name.replace(/[^a-zA-Z0-9_.-]/g, '_')}.openapi.json`;
  document.body.appendChild(link); link.click(); link.remove(); setTimeout(() => URL.revokeObjectURL(url), 1000);
}


function ApiEntry({ entry, document }: { entry: ApiDocumentationSnapshot['entries'][number]; document: ApiDocumentationSnapshot }) {
  if (entry.failure) return <details><summary><strong>{entry.operation.method} {entry.operation.path}</strong> <Tag color="gold">契约待取证</Tag></summary>
    <p>{entry.failure.message}</p><p>该接口尚未建立契约事实，其余接口的文档可独立使用。</p></details>;
  const exported=operationDocument(document,entry.operation), request=requestContract(entry.operation,exported);
  const locations: Record<string,string>={header:'Header',path:'Path',query:'Query',cookie:'Cookie'};
  return <details>
    <summary><strong>{entry.operation.method} {entry.operation.path}</strong> <Tag color={entry.status === 'COMPLETE' ? 'green' : 'gold'}>{entry.status === 'COMPLETE' ? '契约已解析' : '包含解析缺口'}</Tag></summary>
    {entry.operation.implementations.map(impl => <p key={`${impl.projectId}:${impl.signature}`}>{impl.signature}<br />{impl.branch} @ <code>{impl.commitId}</code></p>)}
    <h4>请求参数</h4>
    {Object.entries(request.groups).filter(([location,rows]) => location === 'header' || rows.length).map(([location,rows]) => <section key={location}>
      <h5>{locations[location] || location} 参数</h5>
      {rows.length ? <ContractTable rows={rows} label={`${locations[location] || location} 参数契约`} /> : <p>当前契约未声明 Header 参数。</p>}
    </section>)}
    {request.hasBody && <section><h5>Body · {request.bodyRequired === true ? '必填' : request.bodyRequired === false ? '可选' : '必要性未声明'}</h5>
      <ContractTable rows={request.bodyRows} label="Body 参数契约" /></section>}
    <details><summary>原始请求 Schema</summary><pre>{JSON.stringify(entry.operation.requestSchema, null, 2)}</pre></details>
    <h4>响应契约 · 点击状态码展开</h4>
    {Object.entries(entry.operation.responseSchema || {}).map(([status,schema]) => {
      const response=responseContract(schema);
      const mediaTypes=Object.keys(object(object(object(exported.responses)[status]).content));
      return <details key={status} className="aw-api-response"><summary><strong>{status === 'default' ? '状态码待解析' : `HTTP ${status}`}</strong> · 响应契约</summary>
        <section aria-label={`${status === 'default' ? '默认' : `HTTP ${status}`} 响应契约`}>
          {response.condition && <p><strong>适用条件：</strong>{response.condition}</p>}
          {!!response.exceptions.length && <p><strong>异常声明：</strong>{response.exceptions.join('；')}</p>}
          {response.noBody ? <p>无响应体。</p> : <>
            {!!mediaTypes.length && <p>Content-Type：<code>{mediaTypes.join(' / ')}</code></p>}
            <h5>响应体字段 · {response.type}</h5>
            {response.variants.length ? response.variants.map((rows,i) => <div key={i}><h5>可能的响应结构 {i+1}</h5><ContractTable rows={rows} label={`HTTP ${status} 响应结构 ${i+1}`} /></div>)
              : <ContractTable rows={response.rows} label={`HTTP ${status} 响应字段契约`} />}
          </>}
          <details><summary>原始响应 Schema</summary><pre>{JSON.stringify(schema,null,2)}</pre></details>
        </section>
      </details>;
    })}
    {!!entry.warnings.length && <><h4>解析缺口与说明</h4><ul>{entry.warnings.map((w,i) => <li key={i}>{w}</li>)}</ul></>}
    <details><summary>源码依据 · {entry.sources.length} 份</summary>{entry.sources.map(source => <details key={source.id}><summary>{source.filePath}:{source.lineStart}–{source.lineEnd}{source.truncated ? '（部分内容）' : ''}</summary><pre>{source.text}</pre></details>)}</details>
  </details>;
}

function Exploration({ report, entries }: { report: NonNullable<ApiDocumentationSnapshot['exploration']>; entries: ApiDocumentationSnapshot['entries'] }) {
  const labels = new Map(entries.map(e => [`${e.operation.operationId}@${e.operation.revision}`, `${e.operation.method} ${e.operation.path}`]));
  const sources = new Map(report.sources.map(s => [s.id,s]));
  return <details open className="aw-api-exploration"><summary><strong>跨模块源码探索</strong> · {report.state === 'COMPLETE' ? '本次探索已完成' : '存在未解析项'}</summary>
    <p>{report.summary}</p><p>{report.reads.length} 次工具调用 · {report.sources.length} 份源码证据。以下规则按适用条件关联 API。</p>
    {!!report.checks?.length && <table className="aw-contract-table"><caption>取证覆盖</caption><thead><tr><th>检查项</th><th>状态</th><th>依据与缺口</th></tr></thead><tbody>
      {report.checks.map(check => <tr key={check.area}><td>{({ IMPLEMENTATION:'入口与实现', REGISTRATION:'注册位置', ROUTING:'路由范围', ORDER:'执行顺序', ACTIVATION:'启用条件', ERROR_HANDLING:'异常处理' } as Record<string,string>)[check.area] || check.area}</td>
        <td>{({ VERIFIED:'已核对', NOT_APPLICABLE:'不适用', UNKNOWN:'未查明' } as Record<string,string>)[check.state] || check.state}</td><td>{check.explanation}{check.evidenceIds.map(id => { const source=sources.get(id); return source ? <details key={id}><summary>{source.filePath}:{source.lineStart}</summary><pre>{source.text}</pre></details> : null; })}</td></tr>)}
    </tbody></table>}
    {report.findings.map((finding,i) => <details key={i}><summary>{finding.title}</summary>
      <p>{finding.description}</p><p><strong>适用条件：</strong>{finding.condition}</p>
      <p><strong>关联 API：</strong>{finding.operationRefs.length ? finding.operationRefs.map(ref => labels.get(ref) || ref).join('；') : '关联尚未确认'}</p>
      {finding.evidenceIds.map(id => { const source=sources.get(id); return source && <details key={id}><summary>{source.filePath}:{source.lineStart}–{source.lineEnd}{source.truncated ? '（文件片段）' : ''}</summary><pre>{source.text}</pre></details>; })}
    </details>)}
    {!!report.questions.length && <><h4>未解析范围</h4><ul>{report.questions.map((q,i) => <li key={i}>{q}</li>)}</ul></>}
    <details><summary>探索记录与源码 · {report.reads.length} 次调用</summary>
      {report.reads.map((read,i) => <details key={i}><summary>{i+1}. {read.action} {read.targets.join('、')}</summary><pre>{JSON.stringify({parameters:read.options,result:read.result},null,2)}</pre></details>)}
      {report.sources.map(source => <details key={source.id}><summary>{source.filePath}:{source.lineStart}–{source.lineEnd}</summary><pre>{source.text}</pre></details>)}
    </details>
  </details>;
}

export function ApiDocumentation({ data }: { data: Record<string, unknown> }) {
  const [document, setDocument] = useState<ApiDocumentationSnapshot>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const digest = typeof data.digest === 'string' ? data.digest : '';
  const load = async () => {
    setLoading(true); setError('');
    try { setDocument(await businessTesting.documentationSnapshot(digest)); }
    catch (e) { setError(errorText(e)); } finally { setLoading(false); }
  };
  if (!digest) return data.state === 'EXPLORING'
    ? <p>正在跨模块探索源码 · 已完成 {Array.isArray(object(data.exploration).reads) ? (object(data.exploration).reads as unknown[]).length : 0} 次目录、搜索和读取操作。</p>
    : <p>正在读取版本对应的 API 契约，已完成 {Number(data.completedApis || 0)} 个接口。</p>;
  return <div className="aw-test-design aw-api-docs">
    <p>{Number(data.apiCount)} 个 API · {Number(data.partialCount)} 个含解析缺口 · 已保存版本化契约</p>
    {typeof object(data.flowContractIssue).message === 'string' && <Alert type="warning" message="草稿契约待更新" description={String(object(data.flowContractIssue).message)} />}
    {Number(data.unresolvedCount) > 0 && <p>{Number(data.unresolvedCount)} 个接口契约尚待取证，具体原因见各接口。</p>}
    <p>文档与用例生成共用此版本的参数、响应结构和状态码。</p>
    {!document && <Button onClick={load} loading={loading}>查看 API 文档</Button>}
    {error && <Alert type="error" message={error} />}
    {document && <>
      {document.scope && <p>{document.scope.branch} @ <code>{document.scope.commitId}</code></p>}
      <Space wrap>{Object.entries(document.documents).map(([service, value]) => <Button key={service} onClick={() => download(service, value.openApi)}>下载 {service} OpenAPI</Button>)}</Space>
      {!!document.warnings.length && <ul>{document.warnings.map((w, i) => <li key={i}>{w}</li>)}</ul>}
      {document.exploration && <Exploration report={document.exploration} entries={document.entries} />}
      {document.entries.toSorted((a,b) => a.operation.path.localeCompare(b.operation.path) || a.operation.method.localeCompare(b.operation.method))
        .map(entry => <ApiEntry key={`${entry.operation.operationId}@${entry.operation.revision}`} entry={entry} document={document} />)}
    </>}
  </div>;
}
