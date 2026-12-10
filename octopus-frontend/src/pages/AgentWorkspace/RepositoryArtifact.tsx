import { Link } from "react-router-dom";
import RepositoryQuestions from "../BackgroundKnowledge/RepositoryQuestions";

export default function RepositoryArtifact({ data }: { data: Record<string, unknown> }) {
  const report = data.report as { summary?: string } | undefined;
  const taskId = typeof data.taskId === "string" ? data.taskId : undefined;
  return <>
    {report?.summary && <p>{report.summary}</p>}
    {taskId && <Link to={`/background/tasks?task=${encodeURIComponent(taskId)}`}>查看背景报告与源码依据</Link>}
    {report && <RepositoryQuestions taskId={taskId} />}
  </>;
}
