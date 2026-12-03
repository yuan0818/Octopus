import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Collapse, Empty, Spin, Table, Tag, Typography } from 'antd';
import { ArrowDownOutlined, ArrowUpOutlined } from '@ant-design/icons';
import { ReactFlow, Background, Controls, MarkerType, Position } from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { useNavigate } from 'react-router-dom';
import { queryApi } from '../../api/query';
import type { EndpointInfo, ImpactPaths, MethodNodeInfo } from '../../types';
import { palette } from '../../theme';
import { methodKey, relatedApis, relationGraph } from './callRelationsModel';

export interface RelationRequest {
  projectId: number; branch: string | null; commitId: string | null;
  className: string; methodName: string; signature: string; depth: number;
}

export default function CallRelations({ request, onLoadingChange }: {request: RelationRequest; onLoadingChange: (loading: boolean) => void}) {
  const navigate = useNavigate();
  const { depth } = request;
  const [response, setResponse] = useState<{data:ImpactPaths;depth:number} | null>(null);
  const [reload, setReload] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [expandUp, setExpandUp] = useState(false);
  const [expandDown, setExpandDown] = useState(false);
  const [selected, setSelected] = useState<MethodNodeInfo | null>(null);
  const [panels, setPanels] = useState<string[]>([]);
  const [apis, setApis] = useState<EndpointInfo[] | null>(null);
  const [apisLoading, setApisLoading] = useState(false);
  const [apisError, setApisError] = useState('');
  const [apiRetry, setApiRetry] = useState(0);
  const canvasRef = useRef<HTMLDivElement>(null);
  const [canvasSize, setCanvasSize] = useState('');
  const apisOpen = panels.includes('apis');
  const hasResult = response !== null;

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry.contentRect;
      if (width > 0 && height > 0) setCanvasSize(`${Math.round(width)}:${Math.round(height)}`);
    });
    observer.observe(canvas);
    return () => observer.disconnect();
  }, [hasResult]);

  useEffect(() => {
    let alive = true; setLoading(true); onLoadingChange(true); setError('');
    void queryApi.impactPaths(request.signature, request.projectId, request.branch, request.commitId, depth, 200)
      .then(r => { if (alive) { setResponse({data:r.data,depth}); setSelected(null); } })
      .catch(() => { if (alive) setError('调用关系加载失败，请重试或检查所选版本是否已完成分析。'); })
      .finally(() => { if (alive) { setLoading(false); onLoadingChange(false); } });
    return () => { alive = false; onLoadingChange(false); };
  }, [request, depth, reload, onLoadingChange]);

  useEffect(() => {
    if (!apisOpen || apis !== null) return;
    let alive = true; setApisLoading(true); setApisError('');
    void queryApi.endpoints(request.projectId, request.branch, request.commitId)
      .then(r => { if (alive) { setApis(r.data); setApisLoading(false); } })
      .catch(() => { if (alive) { setApisError('关联 API 加载失败，请重试。'); setApisLoading(false); } });
    return () => { alive = false; };
  }, [request, apisOpen, apis, apiRetry]);

  const data = response?.data;
  const graph = useMemo(() => data ? relationGraph(data, expandUp, expandDown) : null, [data, expandUp, expandDown]);
  const nodes = useMemo(() => graph?.nodes.map(n => ({id:n.id,position:n.position,sourcePosition:Position.Right,targetPosition:Position.Left,
    style:{width:264,border:0,padding:0,background:'transparent'}, data:{label:
      <div className={`query-relation-node${n.level === 0 ? ' query-relation-node--anchor' : ''}`} title={n.id}>
        <span>{n.level === 0 ? '当前方法' : n.level < 0 ? '上游' : '下游'}</span>
        <strong>{n.method.methodName}</strong><small>{n.method.qualifiedClassName}</small>
      </div>},
  })) || [], [graph]);
  const edges = useMemo(() => graph?.edges.map(e => ({...e,type:'smoothstep',markerEnd:{type:MarkerType.ArrowClosed},
    style:{stroke:palette.primaryBorder,strokeWidth:1.5},label:e.callType === 'DIRECT' ? undefined : e.callType,
  })) || [], [graph]);
  const paths = data ? [...data.upstreamPaths, ...data.downstreamPaths].filter(p => p.steps.length > 1) : [];
  const upstreamCount = new Set(data?.upstreamPaths.flatMap(p => p.steps.map(s => methodKey(s.method))).filter(id => id !== methodKey(data.anchor))).size;
  const downstreamCount = new Set(data?.downstreamPaths.flatMap(p => p.steps.map(s => methodKey(s.method))).filter(id => id !== methodKey(data.anchor))).size;
  const canExpandUp = data?.upstreamPaths.some(p => p.steps.length > 2);
  const canExpandDown = data?.downstreamPaths.some(p => p.steps.length > 2);

  return <Card className="query-relations" title="调用关系" aria-label="调用关系结果">
    <div className="query-relation-summary"><Typography.Text code copyable>{request.signature}</Typography.Text>
      {response && <span>已查询 {response.depth} 层 · {graph?.nodes.length || 0} 个可见方法</span>}</div>
    {error && <Alert type="error" showIcon message={error} description={data ? '下方保留上一次成功查询的结果。' : undefined}
      action={<Button onClick={() => setReload(v => v + 1)}>重试</Button>} />}
    {loading && !data && <div className="query-relations-loading"><Spin tip="正在读取上下游调用关系…"><div /></Spin></div>}
    {data && graph && <>
      {data.truncated && <Alert type="info" showIcon message="当前展示限定深度和数量内的调用关系" description="可在顶部表单调整查询深度后重新查询；当前结果可能未覆盖全部路径。" />}
      <div className="query-relation-toolbar">
        {(canExpandUp || canExpandDown) && <div className="query-action-buttons">
          {canExpandUp && <Button icon={<ArrowUpOutlined />} disabled={loading} onClick={() => setExpandUp(v => !v)}>{expandUp ? '收起上游' : '展开上游'}（{upstreamCount}）</Button>}
          {canExpandDown && <Button icon={<ArrowDownOutlined />} disabled={loading} onClick={() => setExpandDown(v => !v)}>{expandDown ? '收起下游' : '展开下游'}（{downstreamCount}）</Button>}
        </div>}<span>箭头表示调用方向，点击方法查看详情</span>
      </div>
      {!graph.edges.length && <p className="query-relation-empty">该版本中未发现此方法的上下游调用。</p>}
      <Spin spinning={loading}><div ref={canvasRef} className="query-relation-canvas">
        <ReactFlow key={`${response.depth}:${expandUp}:${expandDown}:${reload}:${canvasSize}`} nodes={nodes} edges={edges} nodesDraggable={false} nodesConnectable={false}
          onNodeClick={(_,node) => setSelected(graph.nodes.find(n => n.id === node.id)?.method || null)} fitView fitViewOptions={{padding:0.25,maxZoom:1}}
          minZoom={0.1} maxZoom={2} aria-label="上下游调用关系图"><Background /><Controls showInteractive={false} /></ReactFlow>
      </div></Spin>
      {selected && <div className="query-method-detail"><Typography.Text code copyable>{methodKey(selected)}</Typography.Text>
        <Button onClick={() => navigate(`/query/class?name=${encodeURIComponent(selected.qualifiedClassName)}`)}>查看类详情</Button>
        <Button type="text" onClick={() => setSelected(null)}>收起详情</Button></div>}
      <Collapse activeKey={panels} onChange={keys => setPanels(Array.isArray(keys) ? keys : [keys])} items={[
        {key:'paths',label:`路径明细（${paths.length}）`,children: <div className="query-relation-paths">
          {!paths.length && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无调用路径" />}
          {paths.map((path,index) => <div className="query-relation-path" key={index}><Tag>{path.direction === 'UPSTREAM' ? '上游' : '下游'}</Tag>
            {path.steps.map((s,i) => <span key={i} title={methodKey(s.method)}>{i > 0 && ' → '}{s.method.qualifiedClassName.split('.').pop()}.{s.method.methodName}</span>)}</div>)}
        </div>},
        {key:'apis',label:'关联 API',children:<>
          <p className="query-relation-hint">展示当前项目、版本和查询深度内，可沿上游路径到达所选方法的 API。可增加查询深度查看更多入口。</p>
          {apisError ? <Alert type="error" message={apisError} action={<Button onClick={() => setApiRetry(v => v + 1)}>重试</Button>} />
            : <Table<EndpointInfo> loading={apisLoading} dataSource={relatedApis(data, apis || [])} size="small" scroll={{x:600}}
              rowKey={r => JSON.stringify([r.httpMethod,r.path,r.signature])}
              locale={{emptyText:apis === null ? '正在加载…' : '当前查询范围内未找到关联 API'}} pagination={{pageSize:10,hideOnSinglePage:true}}
              columns={[{title:'请求方法',dataIndex:'httpMethod',width:110},{title:'API',dataIndex:'path'},
                {title:'入口方法',render:(_,r) => `${r.qualifiedClassName}.${r.methodName}`}]} />}
        </>},
      ]} />
    </>}
  </Card>;
}
