import { useEffect, useState } from 'react';
import { Alert, App, Button, Empty, Input, Modal, Select, Space, Spin, Tag } from 'antd';
import { ArrowDownOutlined, ArrowUpOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { projectContextApi as api, type VariableGroup, type VariableGroupSave } from '../../api/projectContext';
import { Field, ValueInput } from './FormControls';
import { defaultValue, errorText, typeOptions } from './workbenchModel';
import { environmentLabel } from './environmentModel';

export default function VariableGroupsPanel({ repositoryKey, ids, disabled, encryptionReady, refreshKey, onChange, onSaved }: {
  repositoryKey: string | null; ids: string[]; disabled: boolean; encryptionReady: boolean;
  onChange: (ids: string[]) => void; onSaved: () => void;
  refreshKey: number;
}) {
  const { message, modal } = App.useApp();
  const [groups, setGroups] = useState<VariableGroup[]>([]);
  const [loading, setLoading] = useState(true); const [busy, setBusy] = useState(false);
  const [error, setError] = useState(''); const [editorError, setEditorError] = useState('');
  const [library, setLibrary] = useState(false); const [editing, setEditing] = useState<VariableGroupSave | null>(null);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    void api.variableGroups(repositoryKey).then(items => { if (alive) { setGroups(items); setError(''); } })
      .catch(e => { if (alive) setError(errorText(e)); }).finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; };
  }, [repositoryKey, reload, refreshKey]);
  const startEdit = (group?: VariableGroup) => {
    setEditorError(''); setLibrary(false);
    setEditing(group ? { id: group.id, version: group.version, repositoryKey: group.repositoryKey, name: group.name, variables: group.variables.map(v => ({...v})) }
      : { repositoryKey, name: '', variables: [{ key: '', type: 'string', value: '' }] });
  };
  const save = async () => {
    if (!editing || busy) return;
    setBusy(true); setEditorError('');
    try {
      const group = await api.saveVariableGroup(editing);
      setGroups(items => [...items.filter(g => g.id !== group.id), group].sort((a,b) => a.name.localeCompare(b.name)));
      if (!editing.id && ids.length < 20) onChange([...ids, group.id]);
      message.success(editing.id ? '变量组已保存，已绑定的环境将使用新值' : ids.length < 20 ? '变量组已创建，保存环境后完成绑定' : '变量组已创建，可解除其他绑定后再添加');
      setEditing(null); onSaved();
    } catch (e) { setEditorError(errorText(e)); } finally { setBusy(false); }
  };
  const remove = (group: VariableGroup) => modal.confirm({
    title: `删除变量组“${group.name}”？`, content: '此变量组未被任何环境绑定。删除后其变量定义将被移除。', okText: '删除', okButtonProps: { danger: true }, cancelText: '取消',
    onOk: async () => { try { await api.deleteVariableGroup(group); setGroups(items => items.filter(g => g.id !== group.id)); } catch(e) { message.error(errorText(e)); throw e; } },
  });
  const move = (index: number, offset: number) => { const next = [...ids]; [next[index], next[index + offset]] = [next[index + offset], next[index]]; onChange(next); };
  const editingGroup = groups.find(g => g.id === editing?.id);
  return <section className="bt-variable-groups" aria-label="环境绑定的变量组">
    <div className="bt-section-heading"><div><h3>绑定变量组</h3><p>一个环境可绑定多组变量，同一组可以复用到多个环境。下方组覆盖上方同名变量，类型必须一致。</p></div>
      <Button disabled={disabled || loading} onClick={() => setLibrary(true)}>管理变量组</Button></div>
    {error && <Alert type="error" message={error} action={<Button onClick={() => setReload(v => v + 1)}>重试</Button>} />}
    {loading ? <Spin /> : <>
      {!ids.length && <div className="bt-variable-group-empty">尚未绑定变量组。可以组合公共配置、账号数据、业务参数等不同用途的变量。</div>}
      {ids.map((id, index) => {
        const group = groups.find(g => g.id === id);
        return <div className="bt-variable-group-card" key={id}>
          <div><span className="bt-muted">{index + 1}.</span> <strong>{group?.name || '变量组暂不可用'}</strong> <Tag>{group?.variables.length ?? '—'} 个变量</Tag>
            {group && <Tag>{group.repositoryKey ? '项目变量组' : '工作空间变量组'}</Tag>}
            <p className="bt-muted">{group?.variables.map(v => v.key).join(' · ') || '暂无变量'}</p></div>
          <Space wrap><Button aria-label={`上移变量组 ${group?.name || id}`} icon={<ArrowUpOutlined />} disabled={disabled || index === 0} onClick={() => move(index, -1)} />
            <Button aria-label={`下移变量组 ${group?.name || id}`} icon={<ArrowDownOutlined />} disabled={disabled || index === ids.length - 1} onClick={() => move(index, 1)} />
            <Button disabled={disabled || !group} onClick={() => startEdit(group)}>编辑变量</Button>
            <Button disabled={disabled} onClick={() => onChange(ids.filter(value => value !== id))}>解除绑定</Button></Space>
        </div>;
      })}
      <Space wrap className="bt-variable-group-add">
        <Select<string> aria-label="选择要绑定的变量组" showSearch optionFilterProp="label" value={undefined} placeholder="选择已有变量组" style={{ minWidth: 240 }} disabled={disabled || !!error || ids.length >= 20}
          notFoundContent="没有可绑定的变量组，可先新建" options={groups.filter(g => !ids.includes(g.id)).map(g => ({ value: g.id, label: `${g.name} · ${g.variables.length} 个变量${g.repositoryKey ? '' : ' · 全局'}` }))}
          onChange={id => onChange([...ids, id])} />
        <Button icon={<PlusOutlined />} disabled={disabled || !!error || !encryptionReady} onClick={() => startEdit()}>新建变量组</Button>
      </Space>
      <p className="bt-muted">绑定、解绑和顺序调整在点击“保存环境与变量”后生效。环境专属变量优先于当前层级的变量组。</p>
    </>}
    {!encryptionReady && <Alert type="warning" message="变量组加密存储尚未配置，请先配置存储密钥。" />}
    <Modal title="管理变量组" open={library} onCancel={() => setLibrary(false)} footer={<Button onClick={() => setLibrary(false)}>关闭</Button>} width={860}>
      <p>维护可复用的变量定义。已绑定的组需先在所有环境解除绑定，再删除。</p>
      <Space><Button type="primary" icon={<PlusOutlined />} disabled={!encryptionReady} onClick={() => startEdit()}>新建变量组</Button><Button onClick={() => setReload(v => v + 1)}>刷新</Button></Space>
      {!groups.length && <Empty description="暂无变量组" />}
      {groups.map(group => <div className="bt-variable-group-card" key={group.id}>
        <div><strong>{group.name}</strong> <Tag>{group.variables.length} 个变量</Tag><Tag>{group.repositoryKey ? '项目' : '工作空间'}</Tag>
          <p className="bt-muted">{group.bindings.length ? `绑定于 ${group.bindings.map(b => `${environmentLabel(b.environment)} · ${b.repositoryKey ? b.modulePath || '项目默认' : '工作空间'}`).join('、')}` : '未绑定环境'}</p></div>
        <Space><Button onClick={() => startEdit(group)}>编辑</Button><Button danger disabled={!!group.bindings.length || ids.includes(group.id)} onClick={() => remove(group)}>删除</Button></Space>
      </div>)}
    </Modal>
    <Modal title={editing?.id ? '编辑变量组' : '新建变量组'} open={!!editing} onCancel={() => { if (!busy) setEditing(null); }} onOk={() => void save()} width={860}
      confirmLoading={busy} okButtonProps={{ disabled: !editing?.name.trim() || !encryptionReady }} cancelButtonProps={{ disabled: busy }} closable={!busy} maskClosable={!busy} okText="保存变量组" cancelText="取消">
      {editing && <>
        <p className="bt-muted">{editing.repositoryKey ? '当前项目可复用' : '工作空间各项目可复用'} · 保存普通配置与测试数据；连接密码使用环境中的独立凭据字段。</p>
        {!!editingGroup?.bindings.length && <Alert type="info" message={`保存后将更新 ${editingGroup.bindings.length} 处环境绑定使用的值。正在运行的测试仍使用已解析的配置。`} />}
        {editorError && <Alert type="error" showIcon message={editorError} />}
        <Field label="变量组名称"><Input aria-label="变量组名称" maxLength={120} disabled={busy} value={editing.name} placeholder="例如：公共配置、测试账号、订单参数" onChange={e => setEditing({...editing, name: e.target.value})} /></Field>
        {editing.variables.map((v, i) => <div className="bt-param" key={i}>
          <div className="bt-form-grid">
            <Field label={`组内变量 ${i + 1} key`}><Input aria-label={`组内变量 ${i + 1} key`} disabled={busy} value={v.key} maxLength={120} placeholder="例如 tenantId" onChange={e => setEditing({...editing,variables:editing.variables.map((item,j)=>j===i?{...item,key:e.target.value}:item)})} /></Field>
            <Field label={`组内变量 ${i + 1} 类型`}><Select disabled={busy} value={v.type} options={typeOptions} onChange={type => setEditing({...editing,variables:editing.variables.map((item,j)=>j===i?{...item,type,value:defaultValue(type)}:item)})} /></Field>
          </div>
          <fieldset disabled={busy} style={{ border: 0, padding: 0 }}><ValueInput label={`组内变量 ${i + 1} value`} type={v.type} value={v.value} onChange={value => setEditing({...editing,variables:editing.variables.map((item,j)=>j===i?{...item,value}:item)})} /></fieldset>
          <Button danger type="text" icon={<DeleteOutlined />} disabled={busy} onClick={() => setEditing({...editing,variables:editing.variables.filter((_,j)=>j!==i)})}>删除变量</Button>
        </div>)}
        <Button icon={<PlusOutlined />} disabled={busy || editing.variables.length >= 100} onClick={() => setEditing({...editing,variables:[...editing.variables,{key:'',type:'string',value:''}]})}>添加变量</Button>
      </>}
    </Modal>
  </section>;
}
