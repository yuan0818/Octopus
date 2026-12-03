import { useEffect, useState } from "react";
import { Alert, Select } from "antd";
import { queryApi } from "../../api/query";
import type { RepositoryScope, RepositoryVersion } from "../../types";
import type { ContextScope } from "../../api/projectContext";
import { Field } from "./FormControls";
import { errorText } from "./workbenchModel";
import { catalogBranches, catalogModuleIds } from "./apiCatalogModel";

export default function ProjectScopeFields({ value, onChange, withVersion = false, disabled = false, repositoryLabel = '项目', baseCommitId, onBaseCommitChange }: {
  value: ContextScope; onChange: (value: ContextScope) => void; withVersion?: boolean; disabled?: boolean; repositoryLabel?: string;
  baseCommitId?: string | null; onBaseCommitChange?: (commitId: string) => void;
}) {
  const [scopes, setScopes] = useState<RepositoryScope[]>([]);
  const [versions, setVersions] = useState<RepositoryVersion[]>([]);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  useEffect(() => { let alive = true; void queryApi.repositoryScopes().then(r => { if (alive) setScopes(r.data); })
    .catch(e => { if (alive) setError(errorText(e)); }); return () => { alive = false; }; }, []);
  const scope = scopes.find(s => s.key === value.repositoryKey);
  const paths = [...new Set(scope?.modules.filter(m => !withVersion || !value.branch || catalogModuleIds(scope, m.modulePath, value.branch).includes(m.projectId)).map(m => m.modulePath) || [])].sort();
  const branches = scope ? catalogBranches(scopes, scope.key) : [];
  useEffect(() => {
    let alive = true; setVersions([]); setLoading(false);
    if (withVersion && scope && value.branch) {
      setLoading(true); setError("");
      const ids = value.modulePaths?.length ? [...new Set(value.modulePaths.flatMap(path => catalogModuleIds(scope, path, value.branch)))] : undefined;
      void queryApi.repositoryVersions(scope.key, value.branch, ids).then(r => { if (alive) setVersions(r.data); })
        .catch(e => { if (alive) setError(errorText(e)); }).finally(() => { if (alive) setLoading(false); });
    }
    return () => { alive = false; };
  }, [scope, value.branch, value.modulePaths, withVersion]);
  return <div className="bt-form-grid">
    <Field label={repositoryLabel}><Select showSearch allowClear optionFilterProp="label" disabled={disabled} value={value.repositoryKey || undefined}
      placeholder={`选择已分析的${repositoryLabel}`} notFoundContent={`暂无已分析的${repositoryLabel}，请先添加仓库并完成代码分析`} options={scopes.map(s => ({ value: s.key, label: s.name }))}
      onChange={repositoryKey => onChange({ repositoryKey: repositoryKey || '', branch: "", commitId: "" })} /></Field>
    {withVersion && <>
      <Field label="分支"><Select disabled={!scope || disabled} value={value.branch || undefined} placeholder="选择已分析分支"
        options={branches.map(value => ({ value }))} onChange={branch => {
          const kept = value.modulePaths?.filter(path => scope && catalogModuleIds(scope, path, branch).length);
          onChange({ ...value, branch, modulePaths: kept?.length ? kept : undefined, commitId: "" });
        }} /></Field>
      <Field label={onBaseCommitChange ? '目标提交' : '提交'}><Select showSearch optionFilterProp="label" disabled={!versions.length || disabled} loading={loading} value={value.commitId || undefined}
        placeholder={value.branch && !loading ? "请选择已分析提交" : "先选择分支"}
        options={versions.map(v => ({ value: v.commitId, label: `${v.commitId.slice(0, 8)} · ${v.projectIds.length} 个模块已分析${v.missingProjectIds.length ? ` / ${v.missingProjectIds.length} 个缺失` : ""}` }))}
        onChange={commitId => onChange({ ...value, commitId })} /></Field>
      {onBaseCommitChange && <Field label="基线提交"><Select aria-label="基线提交" showSearch optionFilterProp="label" disabled={!versions.length || disabled} loading={loading} value={baseCommitId || undefined}
        placeholder="选择变更前的已分析提交" options={versions.filter(v => v.commitId.toLowerCase() !== value.commitId?.toLowerCase()).map(v => ({ value: v.commitId, label: `${v.commitId.slice(0, 8)} · ${v.projectIds.length} 个模块已分析${v.missingProjectIds.length ? ` / ${v.missingProjectIds.length} 个缺失` : ''}` }))}
        onChange={onBaseCommitChange} /></Field>}
    </>}
    <Field label={withVersion ? "模块范围（可选）" : "配置层级"} hint={withVersion ? `留空时使用当前${repositoryLabel}的全部模块` : "项目默认值会被模块继承，模块可以覆盖"}>
      {withVersion ? <Select mode="multiple" allowClear showSearch optionFilterProp="label" disabled={!scope || disabled}
        value={value.modulePaths || []} placeholder="全部模块" options={paths.map(p => ({ value: p, label: p === "." ? "根目录源码" : p }))}
        onChange={modulePaths => onChange({ ...value, modulePaths: modulePaths.length ? modulePaths : undefined, commitId: "" })} />
        : <Select showSearch optionFilterProp="label" disabled={!scope || disabled} value={value.modulePaths?.[0] || ""}
          options={[{ value: "", label: "整个项目 · 默认配置" }, ...paths.map(p => ({ value: p, label: p === "." ? "根目录源码模块" : p }))]}
          onChange={modulePath => onChange({ ...value, modulePaths: modulePath ? [modulePath] : undefined })} />}
    </Field>
    {error && <Alert style={{ gridColumn: "1 / -1" }} type="error" showIcon message={error} />}
  </div>;
}
