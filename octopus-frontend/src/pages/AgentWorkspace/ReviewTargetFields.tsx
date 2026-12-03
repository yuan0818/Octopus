import { useEffect, useState } from 'react';
import { Alert, Select } from 'antd';
import { queryApi } from '../../api/query';
import { reviewApi } from '../../api/review';
import type { ContextScope } from '../../api/projectContext';
import type { ReviewTarget } from '../../api/agentWorkspace';
import type { RepositoryScope } from '../../types';

type CodeClass={id:number;qualified_name:string};
type CodeMethod={method_name:string;method_signature:string};
export default function ReviewTargetFields({scope,value,onChange,disabled}:{scope:ContextScope|null;value?:ReviewTarget|null;onChange:(value:ReviewTarget|null)=>void;disabled:boolean}) {
  const [modules,setModules]=useState<RepositoryScope['modules']>([]);
  const [classes,setClasses]=useState<CodeClass[]>([]);const [methods,setMethods]=useState<CodeMethod[]>([]);
  const [query,setQuery]=useState('');const [error,setError]=useState('');const [loading,setLoading]=useState(false);
  const classId=classes.find(c=>c.qualified_name===value?.className)?.id;
  useEffect(()=>{let alive=true;setModules([]);setError('');void queryApi.repositoryScopes().then(r=>{if(alive)setModules(r.data.find(s=>s.key===scope?.repositoryKey)?.modules.filter(m=>!scope?.modulePaths?.length||scope.modulePaths.includes(m.modulePath))||[]);}).catch(e=>{if(alive)setError(e.message);});return()=>{alive=false;};},[scope?.repositoryKey,JSON.stringify(scope?.modulePaths)]);
  useEffect(()=>{let alive=true;setClasses([]);if(!value?.projectId||!scope?.commitId)return;setLoading(true);const timer=setTimeout(()=>{void reviewApi.listClasses(value.projectId,query||value.className||undefined,scope.branch,scope.commitId).then(data=>{if(alive){setClasses(data);setError('');}}).catch(e=>{if(alive)setError(e.message);}).finally(()=>{if(alive)setLoading(false);});},250);return()=>{alive=false;clearTimeout(timer);};},[value?.projectId,query,value?.className,scope?.branch,scope?.commitId]);
  useEffect(()=>{let alive=true;setMethods([]);if(!classId||!scope?.commitId)return;void reviewApi.listMethods(classId,undefined,scope.branch,scope.commitId).then(data=>{if(alive)setMethods(data);}).catch(e=>{if(alive)setError(e.message);});return()=>{alive=false;};},[classId,scope?.branch,scope?.commitId]);
  return <section aria-label="代码审查入口"><p>选择当前仓库版本中的代码入口，审查会沿该方法的调用链取证。</p>{error&&<Alert type="error" showIcon message={error}/>}
    <div className="aw-context-fields">
      <label>审查模块<Select aria-label="审查模块" disabled={disabled||!modules.length} value={value?.projectId} placeholder="选择模块" options={modules.map(m=>({value:m.projectId,label:m.modulePath||m.name}))} onChange={projectId=>{setQuery('');onChange({projectId,className:'',methodName:''});}}/></label>
      <label>入口类<Select aria-label="审查入口类" showSearch filterOption={false} onSearch={setQuery} loading={loading} disabled={disabled||!value?.projectId} value={value?.className||undefined} placeholder="搜索完整类名" options={[...new Set(classes.map(c=>c.qualified_name))].map(name=>({value:name,label:name}))} onChange={className=>{setQuery('');onChange({...value!,className,methodName:''});}}/></label>
      <label>入口方法<Select aria-label="审查入口方法" showSearch optionFilterProp="label" disabled={disabled||!classId} value={value?.methodName||undefined} placeholder="选择入口方法" options={[...new Set(methods.map(m=>m.method_name).filter(name=>!name.startsWith('<')))].map(name=>({value:name,label:name+(methods.filter(m=>m.method_name===name).length>1?'（含重载）':'')}))} onChange={methodName=>onChange({...value!,methodName})}/></label>
    </div>
  </section>;
}
