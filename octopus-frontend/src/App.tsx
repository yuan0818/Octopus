import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { App as AntApp, ConfigProvider } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import AppLayout from './components/Layout';
import './App.css';
import { antdTheme } from './theme';
import Dashboard from './pages/Dashboard';
import AgentWorkspacePage from './pages/AgentWorkspace';
import RepoList from './pages/Repos';
import AnalysisList from './pages/Analysis';
import TaskDetail from './pages/Analysis/TaskDetail';
import CallGraph from './pages/Query/CallGraph';
import ClassDetail from './pages/Query/ClassDetail';
import EndpointsPage from './pages/Query/Endpoints';
import ReviewPage from './pages/Review';
import ReviewHistoryPage from './pages/ReviewHistory';
import AdminPage from './pages/Admin';
import ChangeSummaryPage from './pages/ChangeSummary';
import ScenariosPage from './pages/Scenarios';
import ScenarioEdit from './pages/Scenarios/ScenarioEdit';
import TestingConsole from './pages/BusinessTesting/Console';
import RunReportPage from './pages/BusinessTesting/RunReportPage';
import BackgroundTasksPage from './pages/BackgroundKnowledge/Tasks';
import BackgroundAnalysisPage from './pages/BackgroundKnowledge/Analysis';
import BackgroundKnowledgePage, { LegacyBackgroundRedirect } from './pages/BackgroundKnowledge';

export default function App() {
  return (
    <ConfigProvider locale={zhCN} theme={antdTheme}>
      <AntApp>
      <BrowserRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <Routes>
          <Route path="/" element={<Navigate to="/agent" replace />} />
          <Route path="/agent" element={<AgentWorkspacePage />} />
          <Route path="/agent/:sessionId" element={<AgentWorkspacePage />} />
          <Route element={<AppLayout />}>
            <Route path="/console" element={<Dashboard />} />
            <Route path="/repos" element={<RepoList />} />
            <Route path="/analysis" element={<AnalysisList />} />
            <Route path="/analysis/:taskId" element={<TaskDetail />} />
            <Route path="/query/callgraph" element={<CallGraph />} />
            <Route path="/query/class" element={<ClassDetail />} />
            <Route path="/query/endpoints" element={<EndpointsPage />} />
            <Route path="/change-summary" element={<ChangeSummaryPage />} />
            <Route path="/scenarios" element={<ScenariosPage />} />
            <Route path="/background" element={<LegacyBackgroundRedirect />} />
            <Route path="/background/query" element={<BackgroundKnowledgePage />} />
            <Route path="/background/analysis" element={<BackgroundAnalysisPage />} />
            <Route path="/background/tasks" element={<BackgroundTasksPage />} />
            <Route path="/business-testing/repository-analysis" element={<LegacyBackgroundRedirect />} />
            <Route path="/business-testing/:area?" element={<TestingConsole />} />
            <Route path="/business-testing/results/:runId" element={<RunReportPage />} />
            <Route path="/scenarios/edit" element={<ScenarioEdit />} />
            <Route path="/scenarios/edit/:id" element={<ScenarioEdit />} />
            <Route path="/review" element={<ReviewPage />} />
            <Route path="/review/history" element={<ReviewHistoryPage />} />
            <Route path="/admin" element={<AdminPage />} />
          </Route>
        </Routes>
      </BrowserRouter>
    </AntApp>
  </ConfigProvider>
  );
}
