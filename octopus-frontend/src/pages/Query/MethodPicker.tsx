import { useEffect, useState } from 'react';
import { Alert, Select } from 'antd';
import { queryApi, type LookupClass, type LookupMethod } from '../../api/query';

export default function MethodPicker({ projectId, branch, commitId, onChange }: {
  projectId?: number; branch: string | null; commitId: string | null;
  onChange: (className: string, methodName: string, signature?: string) => void;
}) {
  const [classes, setClasses] = useState<LookupClass[]>([]);
  const [methods, setMethods] = useState<LookupMethod[]>([]);
  const [selectedClass, setSelectedClass] = useState<LookupClass>();
  const [selectedMethod, setSelectedMethod] = useState<LookupMethod>();
  const [classSearch, setClassSearch] = useState('');
  const [methodSearch, setMethodSearch] = useState('');
  const [classesLoading, setClassesLoading] = useState(false);
  const [methodsLoading, setMethodsLoading] = useState(false);
  const [classError, setClassError] = useState('');
  const [methodError, setMethodError] = useState('');

  useEffect(() => {
    if (projectId == null) return;
    let alive = true;
    setClassesLoading(true); setClassError(''); setClasses([]);
    const timer = setTimeout(() => {
      void queryApi.lookupClasses(projectId, classSearch, branch, commitId)
        .then(r => { if (alive) setClasses(r.data); })
        .catch(() => { if (alive) setClassError('类列表加载失败，请重新搜索。'); })
        .finally(() => { if (alive) setClassesLoading(false); });
    }, 250);
    return () => { alive = false; clearTimeout(timer); };
  }, [projectId, branch, commitId, classSearch]);

  useEffect(() => {
    if (!selectedClass) return;
    let alive = true;
    setMethodsLoading(true); setMethodError(''); setMethods([]);
    const timer = setTimeout(() => {
      void queryApi.lookupMethods(selectedClass.id, methodSearch, branch, commitId)
        .then(r => { if (alive) setMethods(r.data); })
        .catch(() => { if (alive) setMethodError('方法列表加载失败，请重新搜索。'); })
        .finally(() => { if (alive) setMethodsLoading(false); });
    }, 250);
    return () => { alive = false; clearTimeout(timer); };
  }, [selectedClass, branch, commitId, methodSearch]);

  const classOptions = [...classes];
  if (selectedClass && !classOptions.some(c => c.id === selectedClass.id)) classOptions.unshift(selectedClass);
  const methodOptions = [...methods];
  if (selectedMethod && !methodOptions.some(m => m.id === selectedMethod.id)) methodOptions.unshift(selectedMethod);
  return <>
    <div className="query-method-grid">
      <div className="query-field"><span>全限定类名</span>
        <Select aria-label="全限定类名" showSearch allowClear filterOption={false} value={selectedClass?.id}
          placeholder={projectId == null ? '请先选择项目' : '搜索并选择类名'} disabled={projectId == null} loading={classesLoading}
          onSearch={setClassSearch} notFoundContent={classesLoading ? '加载中…' : '暂无匹配类，可输入关键词搜索'}
          options={classOptions.map(c => ({value:c.id, label:c.qualified_name}))}
          onChange={id => { const next = classes.find(c => c.id === id) ?? (selectedClass?.id === id ? selectedClass : undefined);
            setSelectedClass(next); setSelectedMethod(undefined); setMethods([]); setMethodSearch(''); setClassSearch(''); setMethodError('');
            onChange(next?.qualified_name || '', ''); }} />
      </div>
      <div className="query-field"><span>全限定方法名</span>
        <Select aria-label="全限定方法名" showSearch allowClear filterOption={false} value={selectedMethod?.id}
          disabled={!selectedClass} loading={!!selectedClass && methodsLoading} onSearch={setMethodSearch}
          placeholder={selectedClass ? '搜索并选择方法' : '请先选择类名'}
          notFoundContent={methodsLoading ? '加载中…' : '暂无匹配方法，可输入方法名搜索'}
          options={methodOptions.map(m => ({value:m.id,label:m.method_signature}))}
          onChange={id => { const method = methodOptions.find(m => m.id === id); setSelectedMethod(method); setMethodSearch('');
            onChange(selectedClass?.qualified_name || '', method?.method_name || '', method?.method_signature); }} />
      </div>
    </div>
    {(classError || methodError) && <Alert type="error" showIcon message={classError || methodError} />}
  </>;
}
