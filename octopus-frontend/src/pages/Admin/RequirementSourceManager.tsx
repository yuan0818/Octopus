import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Card, Empty, Form, Input, Button, Space, Spin, Tag, App as AntApp } from 'antd';
import { ApiOutlined, SaveOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { reviewApi } from '../../api/review';

interface RequirementSource { sourceType: string; displayName: string; configured: boolean }

/** Registered requirement integrations; show only connections supported by the server. */
export default function RequirementSourceManager() {
  const { message } = AntApp.useApp();
  const [sources, setSources] = useState<RequirementSource[]>([]);
  const [active, setActive] = useState('');
  const [form] = Form.useForm();
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [dirty, setDirty] = useState(false);
  const request = useRef(0);

  const loadConfig = useCallback(async (sourceType: string) => {
    const current = ++request.current;
    setActive(sourceType);
    setLoading(true); setError(''); setDirty(false); form.resetFields();
    try {
      const cfg = await reviewApi.getRequirementConfig(sourceType);
      if (current !== request.current) return;
      form.setFieldsValue({
        baseUrl: cfg?.baseUrl ?? '',
        account: cfg?.account ?? '',
        secret: cfg?.secret ?? '',
      });
    } catch {
      if (current === request.current) setError('连接配置加载失败，请重试。');
    } finally {
      if (current === request.current) setLoading(false);
    }
  }, [form]);

  const load = useCallback(() => {
    const current = ++request.current;
    return reviewApi.fetchRequirementSources().then(data => {
      if (current !== request.current) return;
      setError('');
      const list: RequirementSource[] = Array.isArray(data) ? data : [];
      setSources(list);
      const first = list.find(source => source.configured) ?? list[0];
      if (first) return loadConfig(first.sourceType);
      else { setActive(''); setLoading(false); }
    }).catch(() => {
      if (current === request.current) { setError('第三方集成加载失败，请重试。'); setLoading(false); }
    });
  }, [loadConfig]);

  useEffect(() => {
    const requests = request;
    void load();
    return () => { requests.current++; };
  }, [load]);

  const save = async () => {
    try {
      const values = await form.validateFields();
      setSaving(true);
      await reviewApi.saveRequirementConfig(active, values);
      setSources(items => items.map(source => source.sourceType === active ? { ...source, configured: true } : source));
      await loadConfig(active);
      message.success('已保存');
    } catch (e) {
      if (e && typeof e === 'object' && 'errorFields' in e) return;
      message.error(e instanceof Error ? e.message : '保存失败');
    } finally {
      setSaving(false);
    }
  };

  const test = async () => {
    setTesting(true);
    try {
      const result = await reviewApi.testRequirementConfig(active);
      message.info(result || '测试完成');
    } catch (e) {
      message.error(e instanceof Error ? e.message : '测试失败');
    } finally {
      setTesting(false);
    }
  };

  return (
    <Card title="需求源">
      <p className="integration-description">维护需求管理系统的服务地址和访问凭据。</p>
      {error && <Alert type="error" showIcon message={error} style={{ marginBottom: 16 }} action={<Button onClick={() => { setLoading(true); setError(''); void load(); }}>重试</Button>} />}
      {loading && !sources.length ? <Spin /> : !error && sources.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无可配置的第三方服务" />
      ) : (
        <>
          <Space wrap style={{ marginBottom: 16 }}>
            {sources.map(s => (
              <Button key={s.sourceType} size="small"
                disabled={saving || testing}
                type={active === s.sourceType ? 'primary' : 'default'}
                icon={<ApiOutlined />}
                onClick={() => loadConfig(s.sourceType)}>
                {s.displayName}
                <Tag style={{ marginLeft: 6 }} color={s.configured ? 'green' : 'orange'}>
                  {s.configured ? '已配置' : '未配置'}
                </Tag>
              </Button>
            ))}
          </Space>

          <Spin spinning={loading}><Form form={form} layout="vertical" className="integration-form" disabled={loading || saving || testing || !!error} onValuesChange={() => setDirty(true)}>
            <Form.Item label="服务地址" name="baseUrl"
              rules={[{ required: true, message: '必填，如 https://your-company.atlassian.net' }]}>
              <Input placeholder="https://your-company.atlassian.net" />
            </Form.Item>
            <Form.Item label="账号（Jira 为邮箱）" name="account" rules={[{ required: true }]}>
              <Input placeholder="you@company.com" />
            </Form.Item>
            <Form.Item label="API Token / 密钥" name="secret" rules={[{ required: true }]}>
              <Input.Password placeholder="保存后脱敏显示，保留 **** 表示不修改" />
            </Form.Item>
            <Space>
              <Button type="primary" icon={<SaveOutlined />} loading={saving} onClick={save}>保存</Button>
              <Button icon={<SafetyCertificateOutlined />} loading={testing} disabled={loading || saving || dirty || !!error || !sources.find(source => source.sourceType === active)?.configured} onClick={test}>测试已保存连接</Button>
            </Space>
            {dirty && <p className="integration-description" style={{ marginTop: 12 }}>配置有未保存的修改，保存后可测试连接。</p>}
          </Form></Spin>
        </>
      )}
    </Card>
  );
}
