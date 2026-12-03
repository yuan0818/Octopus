import { Tabs, Card } from 'antd';
import { CloudServerOutlined, ApiOutlined } from '@ant-design/icons';
import ModelManager from './ModelManager';
import './admin.css';
import RequirementSourceManager from './RequirementSourceManager';

export default function AdminPage() {
  return (
    <div className="page-container agent-admin">
      <header className="agent-admin-heading">
        <h1>Agent 配置</h1>
        <p>配置可用模型和外部服务连接。</p>
      </header>
      <Card>
        <Tabs
          defaultActiveKey="models"
          tabPosition="top"
          items={[
            {
              key: 'models',
              label: <span><CloudServerOutlined /> 模型配置</span>,
              children: <ModelManager />,
            },
            {
              key: 'integrations',
              label: <span><ApiOutlined /> 第三方集成</span>,
              children: <RequirementSourceManager />,
            },
          ]} />
      </Card>
    </div>
  );
}
