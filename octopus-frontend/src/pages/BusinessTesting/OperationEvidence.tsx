import type { Operation } from '../../api/businessTesting';

export default function OperationEvidence({ operation }: { operation?: Operation }) {
  if (!operation?.implementations.length) return null;
  const complete = operation.source.kind === 'CODE_CONTRACT';
  return <details className="bt-operation-evidence">
    <summary>{complete ? '查看源码契约依据' : '已定位代码入口，契约待补全'}</summary>
    {operation.implementations.map(impl => <div key={`${impl.projectId}:${impl.signature}`}>
      <p>{impl.branch} · {impl.commitId.slice(0, 8)}</p>
      <code style={{ overflowWrap: 'anywhere' }}>{impl.signature}</code>
    </div>)}
    {complete && <>
      <p>请求参数：{Object.entries(operation.inputs).map(([key, port]) => `${key}（${port.type}${port.required ? '，必填' : ''}）`).join('、') || '无'}</p>
      <p>响应定义：{Object.keys(operation.responseSchema || {}).join('、')}；下方检查项为待审阅断言。</p>
    </>}
  </details>;
}
