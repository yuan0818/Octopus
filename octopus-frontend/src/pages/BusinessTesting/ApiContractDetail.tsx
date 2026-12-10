import ApiRequirements from "./ApiRequirements";
import { useEffect, useState } from 'react';
import { Alert, App, Button, Descriptions, Select, Space, Spin, Tabs, Tag, Tooltip } from 'antd';
import { businessTesting, type ApiCatalogDetail, type Operation } from '../../api/businessTesting';
import ContractTable from '../../components/ContractTable';
import { object, requestContract, responseContract } from '../AgentWorkspace/apiDocumentationModel';
import type { CatalogItem } from './apiCatalogModel';
import { httpMethods } from './codeOperationModel';
import { download, errorText, refOf } from './workbenchModel';
import './api-contract-detail.css';

function Contract({ detail }: { detail: ApiCatalogDetail }) {
  const { operation } = detail;
  const exported = object(object(object(object(detail.document?.openApi).paths)[operation.path])[operation.method.toLowerCase()]);
  const request = requestContract(operation, exported);
  const locations: Record<string, string> = { header: 'Header', path: 'Path', query: 'Query', cookie: 'Cookie' };
  const responses = Object.entries(operation.responseSchema || {}).sort(([a], [b]) => a.localeCompare(b));
  return <>
    <section className="bt-contract-section">
      <h2>请求契约</h2>
      {operation.requestSchema === null && <Alert type="warning" showIcon message="请求契约尚未解析，以下仅展示已知参数" />}
      {Object.entries(request.groups).filter(([location, rows]) => location === 'header' || rows.length).map(([location, rows]) =>
        <div key={location}><h3>{locations[location] || location} 参数</h3>
          {rows.length ? <ContractTable rows={rows} label={`${locations[location] || location} 参数契约`} /> : <p className="bt-muted">当前契约未声明 Header 参数。</p>}
        </div>)}
      <h3>Body {request.hasBody && <Tag>{request.bodyRequired === true ? '必填' : request.bodyRequired === false ? '可选' : '必要性未声明'}</Tag>}</h3>
      {request.hasBody ? <ContractTable rows={request.bodyRows} label="Body 参数契约" /> : <p className="bt-muted">当前契约未声明请求体。</p>}
    </section>
    <section className="bt-contract-section">
      <h2>响应契约</h2>
      <p className="bt-muted">选择状态码查看对应的响应字段与适用条件。</p>
      {!responses.length ? <Alert type="warning" showIcon message="响应状态码与结构尚未解析" /> : <Tabs
        defaultActiveKey={responses.find(([status]) => /^2\d\d$/.test(status))?.[0] || responses[0][0]}
        items={responses.map(([status, schema]) => {
          const response = responseContract(schema);
          const mediaTypes = Object.keys(object(object(object(exported.responses)[status]).content));
          return { key: status, label: status === 'default' ? '未确定状态码' : `HTTP ${status}`, children: <div>
            {response.condition && <p><strong>适用条件：</strong>{response.condition}</p>}
            {!!response.exceptions.length && <p><strong>异常声明：</strong>{response.exceptions.join('；')}</p>}
            {response.noBody ? <p>无响应体。</p> : <>
              {!!mediaTypes.length && <p>Content-Type：<code>{mediaTypes.join(' / ')}</code></p>}
              {response.variants.length ? response.variants.map((rows, i) => <div key={i}><h3>可能的响应结构 {i + 1}</h3><ContractTable rows={rows} label={`HTTP ${status} 响应结构 ${i + 1}`} /></div>)
                : <ContractTable rows={response.rows} label={`HTTP ${status} 响应字段契约`} />}
            </>}
          </div> };
        })} />}
    </section>
    {!!detail.warnings.length && <details className="bt-contract-notes"><summary>契约解析说明 · {detail.warnings.length} 项</summary><ul>{detail.warnings.map((warning, i) => <li key={i}>{warning}</li>)}</ul></details>}
  </>;
}

export default function ApiContractDetail({ item, onPick, pickDisabled }: {
  item: CatalogItem; onPick?: (operation: Operation) => Promise<void>; pickDisabled: boolean;
}) {
  const { message } = App.useApp();
  const [method, setMethod] = useState(item.method === '*' ? '' : item.method);
  const [detail, setDetail] = useState<ApiCatalogDetail>();
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(item.method !== '*');
  const [picking, setPicking] = useState(false);
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    let alive = true;
    if (!method) return;
    const endpoint = item.endpoint;
    const load = async () => {
      if (endpoint) {
        if (!endpoint.projectId || !endpoint.branch || !endpoint.commitId) throw new Error('该 API 缺少固定的分析版本，请先完成代码分析。');
        return businessTesting.catalogDetail({ endpoint: { projectId: endpoint.projectId, branch: endpoint.branch,
          commitId: endpoint.commitId, signature: endpoint.signature, httpMethod: method, path: endpoint.path }, project: item.rootName, module: item.moduleName });
      }
      if (item.operations.length !== 1) throw new Error('接口版本不明确，请返回目录重新选择。');
      return businessTesting.catalogDetail({ operationRef: refOf(item.operations[0]) });
    };
    load().then(value => { if (alive) setDetail(value); }).catch(e => { if (alive) setError(errorText(e)); })
      .finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, [item, method, retry]);
  const pick = async () => {
    if (!detail || !onPick) return;
    setPicking(true);
    try { await onPick(detail.operation); }
    catch (e) { message.error(errorText(e)); }
    finally { setPicking(false); }
  };
  return <div className="bt-api-contract-detail">
    <div className="bt-contract-heading">
      <div className="bt-endpoint-title"><span className={`bt-method ${method.toLowerCase()}`}>{method || '*'}</span><code>{item.path}</code></div>
      <Space wrap>
        {detail && <Tooltip title="按用例库中各流程的最新版本判断，包含已保存的待审用例；覆盖表示会调用此版本的接口，不代表已经执行通过。">
          <Tag color={detail.covered ? 'green' : 'default'}>{detail.covered ? '已被用例覆盖' : '未被用例覆盖'}</Tag>
        </Tooltip>}
        {detail && <Tag color={detail.status === 'COMPLETE' ? 'blue' : 'gold'}>{detail.status === 'COMPLETE' ? '契约已解析' : '契约包含解析缺口'}</Tag>}
        {detail?.document && <Button onClick={() => download(`${detail.operation.operationId}.openapi.json`, JSON.stringify(detail.document!.openApi, null, 2))}>导出 OpenAPI 文档</Button>}
        {onPick && <Button type="primary" disabled={!detail || pickDisabled} loading={picking} onClick={() => void pick()}>添加步骤</Button>}
      </Space>
    </div>
    <Descriptions size="small" column={{ xs: 1, sm: 2, md: 2, lg: 4 }} items={[
      { key: 'project', label: '项目', children: item.rootName }, { key: 'module', label: '模块', children: item.moduleName },
      { key: 'branch', label: '分支', children: item.branch || '未关联' },
      { key: 'commit', label: '分析版本', children: item.commitId ? <code title={item.commitId}>{item.commitId.slice(0, 8)}</code> : '未关联' },
    ]} />
    {item.endpoint && <details className="bt-contract-source"><summary>实现位置</summary><p>{item.endpoint.qualifiedClassName}</p><code>{item.endpoint.signature}</code><p>{item.commitId}</p></details>}
    {item.method === '*' && <label className="bt-contract-method">请求方法 <Select aria-label="请求方法" value={method || undefined} placeholder="选择 HTTP 方法查看契约" options={httpMethods.map(value => ({ value }))} onChange={value => { setDetail(undefined); setError(''); setLoading(true); setMethod(value); }} /></label>}
    {loading && <div className="bt-contract-loading"><Spin /><p>正在读取所选版本的 API 契约与用例覆盖状态…</p></div>}
    {error && <Alert type="error" showIcon message="API 契约加载失败" description={error} action={<Button onClick={() => { setError(''); setLoading(true); setRetry(n => n + 1); }}>重试</Button>} />}
    {detail && <Contract key={refOf(detail.operation)} detail={detail} />}
    {detail && item.rootKey && item.branch && item.commitId && <ApiRequirements key={refOf(detail.operation)} scope={{repositoryKey:item.rootKey,branch:item.branch,commitId:item.commitId,modulePaths:item.moduleKey?[item.moduleKey]:[]}} operationRef={refOf(detail.operation)} />}
  </div>;
}
