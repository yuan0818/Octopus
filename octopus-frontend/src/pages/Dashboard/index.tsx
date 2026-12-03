import { useEffect, useState } from 'react';
import { Card, Table, Tag, Button, Space, Typography, Empty } from 'antd';
import {
  DatabaseOutlined,
  ExperimentOutlined,
  CheckCircleOutlined,
  CloseCircleOutlined,
  CodeOutlined,
  BranchesOutlined,
  ClockCircleOutlined,
  RightOutlined,
  RocketOutlined,
  CommentOutlined,
  PlusOutlined,
  ArrowRightOutlined,
  FolderOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { repoApi } from '../../api/repos';
import { analysisApi } from '../../api/analysis';
import type { RepoConfig, AnalysisTask } from '../../types';
import { palette } from '../../theme';
import './dashboard.css';

const { Text } = Typography;

const statusColors: Record<string, string> = {
  RUNNING: 'processing',
  COMPLETED: 'success',
  FAILED: 'error',
  PENDING: 'default',
  SKIPPED: 'warning',
  DEGRADED: 'warning',
};

export default function Dashboard() {
  const [repos, setRepos] = useState<RepoConfig[]>([]);
  const [tasks, setTasks] = useState<AnalysisTask[]>([]);
  const [loading, setLoading] = useState(true);
  const navigate = useNavigate();

  useEffect(() => {
    Promise.all([
      repoApi.list().catch(() => ({ data: [] })),
      analysisApi.listTasks().catch(() => ({ data: [] })),
    ]).then(([r, t]) => {
      setRepos(r.data);
      setTasks(t.data);
      setLoading(false);
    });
  }, []);

  const running = tasks.filter((t) => t.status === 'RUNNING').length;
  const completed = tasks.filter((t) => t.status === 'COMPLETED').length;
  const failed = tasks.filter((t) => t.status === 'FAILED').length;

  const statCards = [
    { title: '仓库总数', value: repos.length, icon: <DatabaseOutlined />, color: palette.primary },
    { title: '运行中', value: running, icon: <ExperimentOutlined />, color: palette.primary },
    { title: '已完成', value: completed, icon: <CheckCircleOutlined />, color: palette.success },
    { title: '失败', value: failed, icon: <CloseCircleOutlined />, color: palette.error },
  ];

  const taskColumns = [
    {
      title: 'ID',
      dataIndex: 'id',
      width: 60,
      render: (v: number) => <Text code style={{ fontSize: 12 }}>#{v}</Text>,
    },
    {
      title: '标签/路径',
      key: 'tag',
      ellipsis: true,
      render: (_: unknown, r: AnalysisTask) => r.repoConfigId ? r.tag : <Space><FolderOutlined />{r.tag}</Space>,
    },
    {
      title: '分支',
      dataIndex: 'branch',
      width: 120,
      render: (v: string) => v ? <Tag icon={<BranchesOutlined />} color="blue">{v}</Tag> : '-',
    },
    {
      title: '状态',
      dataIndex: 'status',
      width: 120,
      render: (v: string) => <Tag color={statusColors[v]}>{v}</Tag>,
    },
    {
      title: '步骤',
      dataIndex: 'currentStep',
      width: 140,
      ellipsis: true,
      render: (v: string) => <Text type="secondary">{v || '-'}</Text>,
    },
    {
      title: '操作',
      width: 80,
      render: (_: unknown, r: AnalysisTask) => (
        <Button type="link" size="small" onClick={() => navigate(`/analysis/${r.id}`)}>
          详情 <RightOutlined />
        </Button>
      ),
    },
  ];

  const quickActions = [
    { label: '业务测试', desc: '编排接口与业务验证', icon: <BranchesOutlined />, path: '/business-testing/flows' },
    { label: '分析任务', desc: '按 Tag 触发代码分析', icon: <RocketOutlined />, path: '/analysis' },
    { label: '调用图查询', desc: '方法级调用链与影响面', icon: <CodeOutlined />, path: '/query/callgraph' },
    { label: '审查结果', desc: '查看报告与处理审查建议', icon: <CommentOutlined />, path: '/review' },
  ];

  const isFirstTime = !loading && repos.length === 0;

  return (
    <div className="page-container dashboard">
      <header className="dashboard-heading">
        <div><span className="dashboard-eyebrow">CONSOLE OVERVIEW</span><h1>控制台概览</h1><p>从理解代码，到验证每一条业务链路。</p></div>
        <Space><Button icon={<PlusOutlined />} onClick={() => navigate('/repos')}>添加仓库</Button><Button type="primary" icon={<CommentOutlined />} onClick={() => navigate('/agent')}>返回 Agent 工作区</Button></Space>
      </header>

      <section className="dashboard-metrics" aria-label="控制台统计">
        {statCards.map((s) => (
          <div className="dashboard-metric" key={s.title}>
            <div className="dashboard-metric-label"><span>{s.title}</span><span style={{ color: s.color }}>{s.icon}</span></div>
            <strong>{loading ? '—' : s.value}</strong>
            <small>{s.title === '仓库总数' ? '已接入的代码仓库' : '代码分析任务'}</small>
          </div>
        ))}
      </section>

      {isFirstTime && (
        <section className="dashboard-onboarding">
          <div className="dashboard-onboarding-copy">
            <span className="dashboard-eyebrow">开始使用 OCTOPUS</span>
            <h2>让代码成为测试的起点</h2>
            <p>接入第一个仓库，建立代码上下文，让分析、审查和业务验证连在一起。</p>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => navigate('/repos')}>添加第一个仓库</Button>
          </div>
          <ol className="dashboard-start-steps">
            <li><span>01</span><div><strong>连接代码仓库</strong><p>配置 Git 地址、分支与访问凭证</p></div></li>
            <li><span>02</span><div><strong>建立代码上下文</strong><p>分析代码结构、接口与调用关系</p></div></li>
            <li><span>03</span><div><strong>开展业务验证</strong><p>编排业务流程，执行测试与回归</p></div></li>
          </ol>
        </section>
      )}

      <section className="dashboard-shortcuts" aria-labelledby="dashboard-shortcuts-title">
        <div className="dashboard-section-title"><h2 id="dashboard-shortcuts-title">常用工作</h2><span>选择一个入口，继续你的工作</span></div>
        <div className="dashboard-shortcut-grid">
          {quickActions.map((a) => (
            <button type="button" className="dashboard-shortcut" key={a.path} onClick={() => navigate(a.path)}>
              <span className="dashboard-shortcut-icon">{a.icon}</span>
              <span className="dashboard-shortcut-copy"><strong>{a.label}</strong><small>{a.desc}</small></span>
              <ArrowRightOutlined className="dashboard-shortcut-arrow" />
            </button>
          ))}
        </div>
      </section>

      {/* Recent Tasks */}
      <Card
        title={
          <Space>
            <ClockCircleOutlined />
            <span>最近分析任务</span>
          </Space>
        }
        extra={
          <Button type="link" onClick={() => navigate('/analysis')}>
            查看全部 <RightOutlined />
          </Button>
        }
        className="dashboard-table-card"
      >
        {!loading && tasks.length === 0 ? (
          <div className="dashboard-empty-row"><span className="dashboard-empty-icon"><ClockCircleOutlined /></span><div><strong>还没有分析任务</strong><p>仓库就绪后，发起第一次分析，进度和结果会显示在这里。</p></div><Button onClick={() => navigate('/analysis')}>前往分析 <ArrowRightOutlined /></Button></div>
        ) : <Table
          scroll={{ x: 640 }}
          dataSource={tasks.slice(0, 8)}
          rowKey="id"
          size="small"
          pagination={false}
          columns={taskColumns}
          loading={loading}
          locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无分析任务" /> }}
        />}
      </Card>

      {/* Repo Table */}
      {(loading || repos.length > 0) && <Card
        className="dashboard-table-card"
        title={
          <Space>
            <DatabaseOutlined />
            <span>仓库列表</span>
          </Space>
        }
        extra={
          <Button type="link" onClick={() => navigate('/repos')}>
            管理 <RightOutlined />
          </Button>
        }
      >
        <Table
          scroll={{ x: 640 }}
          dataSource={repos}
          rowKey="id"
          size="small"
          pagination={false}
          loading={loading}
          locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无仓库，点击右上角「管理」添加" /> }}
          columns={[
            { title: 'ID', dataIndex: 'id', width: 60, render: (v: number) => <Text code style={{ fontSize: 12 }}>#{v}</Text> },
            { title: '仓库 URL', dataIndex: 'repoUrl', ellipsis: true, render: (v: string) => <Text copyable={{ text: v }}>{v}</Text> },
            { title: '分支', dataIndex: 'branch', width: 120, render: (v: string) => <Tag icon={<BranchesOutlined />}>{v}</Tag> },
            { title: '认证', dataIndex: 'authType', width: 80, render: (v: string) => <Tag color={v === 'NONE' ? 'default' : 'blue'}>{v}</Tag> },
            {
              title: '操作',
              width: 160,
              render: (_: unknown, r: RepoConfig) => (
                <Space>
                  <Button type="link" size="small" onClick={() => navigate('/repos')}>管理</Button>
                  <Button type="link" size="small" onClick={() => {
                    const tag = prompt('输入 Tag 名称:');
                    if (tag) analysisApi.start(r.id, tag).then(() => navigate('/analysis'));
                  }}>分析</Button>
                </Space>
              ),
            },
          ]}
        />
      </Card>}
    </div>
  );
}
