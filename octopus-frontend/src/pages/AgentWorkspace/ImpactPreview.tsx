import { Alert, Tag } from 'antd';
import type { Impact, FlowRevision } from '../../api/businessTesting';

export default function ImpactPreview({ data, flows }: { data: Record<string, unknown>; flows: FlowRevision[] }) {
  const impact = data as unknown as Impact;
  return <div>
    <p>{impact.testPoints?.length || 0} 个关联测试 · {impact.unmappedEndpoints?.length || 0} 个入口尚无覆盖</p>
    {impact.codeImpact?.coverage === 'PARTIAL' && <Alert type="warning" message="仅覆盖部分代码范围，请检查缺失项" />}
    {impact.testPoints?.map(point => {
      const flow = flows.find(f => f.definition.flowId === point.flowId && f.definition.revision === point.flowRevision)?.definition;
      return <article className="aw-task" key={`${point.flowId}:${point.flowRevision}:${point.testPointId}`}>
        <strong>{flow?.name || point.flowId} · {flow?.testPoints.find(p => p.id === point.testPointId)?.title || point.testPointId}</strong>
        <p>{point.reason}</p><Tag>版本 {point.flowRevision}</Tag><p>受影响步骤：{point.affectedNodes.map(id => flow?.nodes.find(n => n.id === id)?.label || id).join('、')}</p>
      </article>;
    })}
    {!impact.testPoints?.length && <p>没有匹配到测试不代表无需测试，请检查覆盖缺口。</p>}
    {!!impact.unmappedEndpoints?.length && <p>缺少覆盖：{impact.unmappedEndpoints.join('、')}</p>}
    {impact.codeImpact?.warnings?.map((warning,i) => <p key={i}>{warning}</p>)}
  </div>;
}
