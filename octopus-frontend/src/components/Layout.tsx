import { useState, useMemo } from 'react';
import { Link, Outlet, useNavigate, useLocation } from 'react-router-dom';
import { Layout as AntLayout, Menu, Breadcrumb, Grid, Button } from 'antd';
import type { MenuProps } from 'antd';
import {
  DashboardOutlined,
  DatabaseOutlined,
  ExperimentOutlined,
  SearchOutlined,
  CodeOutlined,
  ApiOutlined,
  CommentOutlined,
  HistoryOutlined,
  SettingOutlined,
  BranchesOutlined,
  DeploymentUnitOutlined,
  DiffOutlined,
  SafetyCertificateOutlined,
  FileSearchOutlined,
  MenuFoldOutlined,
  MenuUnfoldOutlined,
  RobotOutlined,
  ToolOutlined,
} from '@ant-design/icons';
import { BranchCommitProvider } from './BranchCommitContext';
import { businessTestingSearch, backgroundKnowledgePath, backgroundTasksPath } from '../pages/BusinessTesting/navigationModel';
import { testingSections } from '../pages/BusinessTesting/consoleModel';
import '../styles/workspace.css';

const { Sider, Content, Header } = AntLayout;

type MenuItem = Required<MenuProps>['items'][number];

const businessPageIcons = { cases: <BranchesOutlined />, results: <FileSearchOutlined />, apis: <ApiOutlined />, environments: <SafetyCertificateOutlined />, tools: <ToolOutlined /> };
function businessTestingChildren(linkFor: (key: string, title: string) => React.ReactNode): MenuItem[] {
  return testingSections.map(page => ({ key: `/business-testing/${page.key}`, icon: businessPageIcons[page.key], label: linkFor(`/business-testing/${page.key}`, page.title) }));
}

/**
 * 导航按工作阶段分组：代码分析 → 变更与审查 → 业务测试 → 系统。
 * 旧的「场景测试」原型（/scenarios）已不在导航中，路由保留并提示迁移到「业务 API 测试」。
 */
function buildMenu(linkFor: (key: string, title: string) => React.ReactNode, backgroundLinks: MenuItem[]): MenuItem[] {
  return [
    { key: '/console', icon: <DashboardOutlined />, label: '控制台概览' },
    { type: 'group', key: 'g-analysis', label: '代码分析', children: [
      { key: '/repos', icon: <DatabaseOutlined />, label: '仓库管理' },
      { key: '/analysis', icon: <ExperimentOutlined />, label: '分析任务' },
      { key: '/query', icon: <SearchOutlined />, label: '代码查询', children: [
        { key: '/query/callgraph', icon: <BranchesOutlined />, label: '调用图查询' },
        { key: '/query/class', icon: <CodeOutlined />, label: '类详情' },
        { key: '/query/endpoints', icon: <ApiOutlined />, label: '入口列表' },
      ] },
      { key: '/background', icon: <CodeOutlined />, label: '背景知识', children: backgroundLinks },
    ] },
    { type: 'group', key: 'g-review', label: '变更与审查', children: [
      { key: '/change-summary', icon: <DiffOutlined />, label: '变更总结' },
      { key: '/review', icon: <CommentOutlined />, label: '审查结果' },
    ] },
    { type: 'group', key: 'g-testing', label: '业务测试', children: [
      ...businessTestingChildren(linkFor),
    ] },
    { type: 'group', key: 'g-system', label: '系统', children: [
      { key: '/admin', icon: <SettingOutlined />, label: 'Agent 配置' },
    ] },
  ];
}

const breadcrumbMap: Record<string, string> = {
  '/console': '控制台概览',
  '/repos': '仓库管理',
  '/analysis': '分析任务',
  '/background': '背景知识',
  '/background/query': '背景查询',
  '/background/tasks': '任务历史',
  '/scenarios': '场景测试',
  '/business-testing': '业务测试',
  ...Object.fromEntries(testingSections.map(page => [`/business-testing/${page.key}`, page.title])),
  '/change-summary': '变更总结',
  '/review': '审查结果',
  '/review/history': '审查历史',
  '/query': '代码查询',
  '/query/callgraph': '调用图查询',
  '/query/class': '类详情',
  '/query/endpoints': '入口列表',
  '/admin': 'Agent 配置',
};

export default function AppLayout() {
  const [collapsed, setCollapsed] = useState(false);
  const screens = Grid.useBreakpoint();
  const mobile = screens.md === false;
  const navigate = useNavigate();
  const location = useLocation();

  // Match selected key and open sub-menus
  const selectedKey = useMemo(() => {
    const path = location.pathname;
    // Try exact match first, then prefix match (longest first)
    const allKeys = [...testingSections.map(page => `/business-testing/${page.key}`), '/background/query', '/background/tasks', '/background', '/repos', '/analysis', '/review/history', '/review', '/business-testing', '/change-summary', '/query/callgraph', '/query/class', '/query/endpoints', '/admin', '/console'];
    return allKeys.find((k) => path === k || path.startsWith(`${k}/`)) || '/console';
  }, [location.pathname]);

  const openKeys = useMemo(() => {
    if (selectedKey.startsWith('/background')) return ['/background'];
    if (selectedKey.startsWith('/query')) return ['/query'];
    return [];
  }, [selectedKey]);

  const [expandedMenus, setExpandedMenus] = useState(openKeys);
  // 路由切换到新的分组时自动展开它（渲染期间按 openKeys 变化调整，而不是在 effect 中二次渲染）
  const [syncedOpenKeys, setSyncedOpenKeys] = useState(openKeys.join('|'));
  if (syncedOpenKeys !== openKeys.join('|')) {
    setSyncedOpenKeys(openKeys.join('|'));
    setExpandedMenus(current => [...new Set([...current, ...openKeys])]);
  }
  const contextualMenuItems = useMemo<MenuItem[]>(() => {
    const keepSearch = location.pathname.startsWith('/business-testing') ? location.search : '';
    const linkFor = (key: string, title: string) => {
      const query = businessTestingSearch(keepSearch);
      const params = new URLSearchParams(query);
      ['view', 'flowId', 'flowRevision', 'runId', 'caseTaskId', 'id', 'fillTask'].forEach(name => params.delete(name));
      const to = `${key}${params.size ? `?${params}` : ''}`;
      return <Link aria-current={location.pathname === key ? 'page' : undefined} to={to}>{title}</Link>;
    };
    const backgroundLinks: MenuItem[] = [
      { key: '/background/query', icon: <SearchOutlined />, label: <Link to={backgroundKnowledgePath(location.search)}>背景查询</Link> },
      { key: '/background/tasks', icon: <HistoryOutlined />, label: <Link to={backgroundTasksPath(location.search)}>任务历史</Link> },
    ];
    return buildMenu(linkFor, backgroundLinks);
  }, [location.pathname, location.search]);

  // Build breadcrumb items
  const breadcrumbItems = useMemo(() => {
    const path = location.pathname;
    const segments = path.split('/').filter(Boolean);
    const items: { title: React.ReactNode; href?: string }[] = [
      { title: <Link to="/console" aria-label="专业控制台首页"><DashboardOutlined /></Link> },
    ];
    if (segments.length === 0) return items;

    let currentPath = '';
    for (const seg of segments) {
      currentPath += `/${seg}`;
      const label = breadcrumbMap[currentPath];
      if (label) items.push({ title: currentPath === '/business-testing'
        ? <Link to={'/business-testing/cases'}>{label}</Link> : label });
    }
    // Handle /analysis/:taskId
    if (path.startsWith('/analysis/') && segments.length === 2) {
      items.push({ title: `#${segments[1]}` });
    }
    return items;
  }, [location.pathname]);

  return (
    // Provider 包住整个 Layout，向页面 Outlet 提供共享的项目列表与分支/commit 状态；
    // 项目/分支/commit 的选择入口在各页面内部（BranchCommitInlineSelector 等）
    <BranchCommitProvider>
      <AntLayout className="app-shell">
        {mobile && !collapsed && <button type="button" className="app-nav-backdrop" aria-label="关闭导航" onClick={() => setCollapsed(true)} />}
        <Sider
          className="app-sidebar"
          inert={mobile && collapsed}
          collapsible
          breakpoint="lg"
          onBreakpoint={setCollapsed}
          collapsed={collapsed}
          collapsedWidth={mobile ? 0 : 72}
          onCollapse={setCollapsed}
          width={232}
          trigger={null}
          theme="light"
        >
          <Link className="app-brand" to="/console" aria-label="Octopus 专业控制台" onClick={() => { if (mobile) setCollapsed(true); }}>
            <span className="app-brand-icon"><DeploymentUnitOutlined /></span>
            {!collapsed && <span className="app-brand-copy"><strong>Octopus</strong><small>专业控制台</small></span>}
          </Link>
          <Menu
            theme="light"
            mode="inline"
            selectedKeys={[selectedKey]}
            openKeys={collapsed ? undefined : expandedMenus}
            onOpenChange={setExpandedMenus}
            items={contextualMenuItems}
            onClick={({ key, domEvent }) => {
              if (mobile) setCollapsed(true);
              if (domEvent.target instanceof Element && domEvent.target.closest('a')) return;
              if (key === '/background/tasks') { navigate(backgroundTasksPath(location.search)); return; }
              if (key === '/background' || key === '/background/query') { navigate(backgroundKnowledgePath(location.search)); return; }
              navigate(key);
            }}
            className="app-nav"
          />
        </Sider>

        <AntLayout className="app-main" style={{ marginLeft: mobile ? 0 : collapsed ? 72 : 232 }}>
          <Header className="app-header">
            <div className="app-header-path">
              <Button type="text" aria-label={collapsed ? "展开导航" : "收起导航"} onClick={() => setCollapsed(!collapsed)}
                icon={collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />} />
              <Breadcrumb items={breadcrumbItems} />
            </div>
            <Link className="app-agent-return" to="/agent"><RobotOutlined /> 返回 Agent 工作区</Link>
          </Header>
          <Content className="app-content" data-detail-page-root>
            <Outlet />
          </Content>
        </AntLayout>
      </AntLayout>
    </BranchCommitProvider>
  );
}
