import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Empty, InputNumber, Select, Tabs } from 'antd';
import { SearchOutlined } from '@ant-design/icons';
import { queryApi } from '../../api/query';
import { projectOptions } from '../../components/projectOptions';
import { useBranchCommit } from '../../components/branchCommitState';
import BranchCommitInlineSelector from '../../components/BranchCommitInlineSelector';
import type { EntryPointInfo, ProjectInfo } from '../../types';
import MethodPicker from './MethodPicker';
import CallRelations, { type RelationRequest } from './CallRelations';
import './query.css';

export default function CallGraph() {
  const { branch, commitId, setBranch, setCommitId } = useBranchCommit();
  const [activeMode, setActiveMode] = useState<'browse' | 'search'>('browse');
  const [className, setClassName] = useState('');
  const [methodName, setMethodName] = useState('');
  const [signature, setSignature] = useState('');
  const [depth, setDepth] = useState(5);
  const [projects, setProjects] = useState<ProjectInfo[]>([]);
  const [selectedProjectId, setSelectedProjectId] = useState<number>();
  const [entryPoints, setEntryPoints] = useState<EntryPointInfo[]>([]);
  const [entryPointsLoading, setEntryPointsLoading] = useState(false);
  const [projectsLoading, setProjectsLoading] = useState(true);
  const [lookupError, setLookupError] = useState('');
  const [selectedEntryKey, setSelectedEntryKey] = useState<string>();
  const [loading, setLoading] = useState(false);
  const [request, setRequest] = useState<(RelationRequest & {id:number}) | null>(null);
  const requestId = useRef(0);
  const scopeKey = JSON.stringify([selectedProjectId, branch, commitId]);
  const selectMethod = useCallback((cn: string, mn: string, sig = '') => {
    setClassName(cn); setMethodName(mn); setSignature(sig); setRequest(null); setLoading(false);
  }, []);
  useEffect(() => {selectMethod('', '');setSelectedEntryKey(undefined);}, [scopeKey, selectMethod]);
  const entryKey = (ep: EntryPointInfo) => JSON.stringify([ep.signature, ep.entryType, ep.httpMethod, ep.path, ep.displayName]);

  useEffect(() => {
    let alive = true;
    void queryApi.projects().then(r => { if (alive) setProjects(r.data); })
      .catch(() => { if (alive) setLookupError('项目列表加载失败，请刷新重试。'); })
      .finally(() => { if (alive) setProjectsLoading(false); });
    return () => { alive = false; };
  }, []);
  useEffect(() => {
    setEntryPoints([]);
    if (selectedProjectId == null) { setEntryPointsLoading(false); return; }
    let alive = true; setEntryPointsLoading(true); setLookupError('');
    void queryApi.entryPoints(selectedProjectId, undefined, branch, commitId)
      .then(r => { if (alive) setEntryPoints(r.data); })
      .catch(() => { if (alive) setLookupError('入口列表加载失败，请重新选择版本或刷新。'); })
      .finally(() => { if (alive) setEntryPointsLoading(false); });
    return () => { alive = false; };
  }, [selectedProjectId, branch, commitId]);

  return <div className="page-container">
      <Card className="query-filter-card">
        <div className="query-filter-heading"><div><h2>调用图查询</h2><p>选择代码版本，再从 API 入口或方法查看调用关系。</p></div></div>
        <div className="query-scope-grid query-scope-grid--relations">
          <div className="query-field"><span>项目</span>
            <Select aria-label="查询项目" showSearch optionFilterProp="label" value={selectedProjectId} loading={projectsLoading}
              onChange={v => { setSelectedProjectId(v); const p = projects.find(x => x.id === v); setBranch(p?.branch ?? null); setCommitId(p?.commitId ?? null); }}
              placeholder="选择已分析项目" options={projectOptions(projects)} allowClear />
          </div>
          <BranchCommitInlineSelector stretch showLabels projectId={selectedProjectId ?? null} branch={branch} commitId={commitId}
            onBranchChange={setBranch} onCommitChange={setCommitId}
            fallbackBranch={projects.find(p => p.id === selectedProjectId)?.branch}
            fallbackCommitId={projects.find(p => p.id === selectedProjectId)?.commitId} />
          <div className="query-field">
            <label htmlFor="call-relation-depth">查询深度（层）</label>
            <InputNumber id="call-relation-depth" aria-label="查询深度" min={1} max={20} precision={0}
              value={depth} onChange={v => setDepth(v ?? 5)} />
          </div>
        </div>
        {lookupError && <Alert type="error" showIcon message={lookupError} />}
        <Tabs className="query-mode-tabs" activeKey={activeMode} onChange={mode => {
          setActiveMode(mode as 'browse' | 'search'); setSelectedEntryKey(undefined); selectMethod('', '');
        }} items={[{key:'browse',label:'API / 业务入口'},{key:'search',label:'全限定方法'}]} />
        {activeMode === 'browse' ? <div className="query-field">
          <span>API / 业务入口</span>
          <Select aria-label="API / 业务入口" showSearch allowClear optionFilterProp="label" value={selectedEntryKey}
            disabled={selectedProjectId == null} loading={entryPointsLoading}
            placeholder={selectedProjectId == null ? '请先选择项目' : '搜索路径、类名或方法名，选择入口'}
            notFoundContent={entryPointsLoading ? '加载中…' : '当前版本暂无匹配入口'}
            options={entryPoints.map(ep => ({value:entryKey(ep),label:`${ep.entryType === 'HTTP_API' ? `${ep.httpMethod || '*'} ${ep.path || '/'}` : ep.triggerLabel || ep.displayName} · ${ep.qualifiedClassName}.${ep.methodName}`}))}
            onChange={key => { setSelectedEntryKey(key); const ep = entryPoints.find(e => entryKey(e) === key); selectMethod(ep?.qualifiedClassName || '', ep?.methodName || '', ep?.signature || ''); }} />
        </div> : <MethodPicker key={scopeKey} projectId={selectedProjectId} branch={branch} commitId={commitId} onChange={selectMethod} />}
        <div className="query-actions">
          <Button type="primary" icon={<SearchOutlined />} loading={loading} disabled={!signature || selectedProjectId == null}
            onClick={() => { if (selectedProjectId == null || !signature) return; setLoading(true);
              setRequest({id:++requestId.current,projectId:selectedProjectId,branch,commitId,className,methodName,signature,depth}); }}>查看调用关系</Button>
        </div>
      </Card>

    {request ? <CallRelations key={request.id} request={request} onLoadingChange={setLoading} />
      : <Card><Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="选择 API 或方法，查看上下游调用关系" /></Card>}
  </div>;
}
