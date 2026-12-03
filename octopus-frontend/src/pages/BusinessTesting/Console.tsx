import { Link, Navigate, useLocation, useNavigate, useParams } from 'react-router-dom';
import { Button, Dropdown } from 'antd';
import BusinessTestingPage from './index';
import RegressionPage from '../Regression';
import DslWorkbench from '../Dsl';
import ExtensionsPage from '../Extensions';
import { resolveTestingView, testingConsolePath, testingSections, testingViews, type TestingView } from './consoleModel';
import { agentTaskPath } from '../AgentWorkspace/entryModel';
import './workbench.css';

export default function TestingConsole() {
  const { area = '' } = useParams(); const { search } = useLocation(); const navigate = useNavigate();
  const runId = new URLSearchParams(search).get('runId');
  if (runId && ['results', 'runs'].includes(area)) return <Navigate replace to={`/business-testing/results/${encodeURIComponent(runId)}`} />;
  if (area === 'impact') return <Navigate replace to={agentTaskPath('REGRESSION', search)} />;
  if (area === 'environments' && new URLSearchParams(search).get('view') === 'tools') return <Navigate replace to={testingConsolePath('extensions', search)} />;
  if (Object.hasOwn(testingViews, area) || !area) return <Navigate replace to={testingConsolePath((area || 'flows') as TestingView, search)} />;
  const view = resolveTestingView(area, search);
  if (!view) return <Navigate replace to={testingConsolePath('flows', search)} />;
  const section = testingSections.find(s => s.key === area)!;
  const tabs: [TestingView, string][] = area === 'cases' ? [['flows', '用例'], ['tasks', '待采纳建议'], ['scenarios', '运行版本']]
    : area === 'results' ? [['runs', '单次运行'], ['regressions', '批量回归']] : [];
  const advanced: [TestingView, string][] = area === 'cases' ? [['dsl', '从文本编写']] : [];
  const dedicated = view === 'dsl' || view === 'regressions' || view === 'extensions';
  return <div className="bt-console">
    {(tabs.length > 0 || advanced.length > 0) && <div className="bt-console-navigation">
      <nav aria-label={`${section.title}视图`}>{tabs.map(([key, label]) => <Link key={key} aria-current={view === key ? 'page' : undefined} to={testingConsolePath(key, search)}>{label}</Link>)}</nav>
      <div>{area === 'results' && <Button type="primary" onClick={() => navigate(agentTaskPath('REGRESSION', search))}>交给 Agent 回归</Button>}
      {advanced.length > 0 && <Dropdown menu={{ items: advanced.map(([key, label]) => ({key, label:<Link to={testingConsolePath(key, search)}>{label}</Link>})) }}><Button>更多工具</Button></Dropdown>}
      {view === 'dsl' && <Button onClick={() => navigate(testingConsolePath('flows', search))}>返回{section.title}</Button>}</div>
    </div>}
    {dedicated ? <><header className="bt-page-header"><div><h1>{view === 'dsl' ? '从文本编写用例' : section.title}</h1><p>{section.description}</p></div></header>{view === 'dsl' ? <DslWorkbench embedded /> : view === 'regressions' ? <RegressionPage embedded /> : <ExtensionsPage embedded />}</> : <BusinessTestingPage />}
  </div>;
}
