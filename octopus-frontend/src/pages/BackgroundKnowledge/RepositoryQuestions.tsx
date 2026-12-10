import { useEffect, useState } from "react";
import { Alert, Button, Collapse, Input, Space, Spin, Tag } from "antd";
import { projectContextApi as api, type RepositoryQuestion } from "../../api/projectContext";
import { errorText } from "../BusinessTesting/workbenchModel";
import "./questions.css";

function Question({ value, busy, save }: { value: RepositoryQuestion; busy: boolean; save: (value: RepositoryQuestion, answer: string) => Promise<void> }) {
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState("");
  const submit = async (answer: string) => { try { await save(value, answer); setEditing(false); } catch { /* Parent shows the error; keep the draft for retry. */ } };
  return <article className="bk-question">
    <p><strong>{value.question}</strong> <Tag color={value.reply ? "blue" : undefined}>{value.reply ? "已回复" : "未回复"}</Tag></p>
    {!!value.relatedRules.length && <small>相关规则：{value.relatedRules.join("、")}</small>}
    {value.reply && <><p className="bk-question-answer">{value.reply.answer}</p><small>用户补充 · {new Date(value.reply.updatedAt).toLocaleString()}</small></>}
    {editing ? <div className="bk-question-editor">
      <Input.TextArea aria-label={`回复：${value.question}`} value={draft} onChange={e => setDraft(e.target.value)} maxLength={4000} showCount autoSize={{ minRows: 3, maxRows: 10 }} placeholder="补充你了解的信息；不确定的部分可以继续保留。" />
      <Space wrap><Button type="primary" disabled={busy || !draft.trim()} onClick={() => void submit(draft)}>保存回复</Button><Button disabled={busy} onClick={() => setEditing(false)}>取消编辑</Button></Space>
    </div> : <Space wrap><Button disabled={busy} onClick={() => { setDraft(value.reply?.answer || ""); setEditing(true); }}>{value.reply ? "修改回复" : "补充回复（可选）"}</Button>{value.reply && <Button disabled={busy} onClick={() => void submit("")}>撤回回复</Button>}</Space>}
  </article>;
}

export default function RepositoryQuestions({ taskId }: { taskId?: string }) {
  // Keying the inner component isolates unsaved edits and late requests when switching tasks.
  return taskId ? <Questions key={taskId} taskId={taskId} /> : null;
}
function Questions({ taskId }: { taskId: string }) {
  const [questions, setQuestions] = useState<RepositoryQuestion[] | null>(null);
  const [error, setError] = useState(""); const [busy, setBusy] = useState(false); const [refresh, setRefresh] = useState(0);
  useEffect(() => { let live = true; void api.repositoryQuestions(taskId).then(data => { if (live) { setQuestions(data); setError(""); } }).catch(e => { if (live) setError(errorText(e)); }); return () => { live = false; }; }, [taskId, refresh]);
  const save = async (value: RepositoryQuestion, answer: string) => {
    setBusy(true); setError("");
    try { setQuestions(await api.replyRepositoryQuestion(taskId, value.id, { answer, expectedUpdatedAt: value.updatedAt })); }
    catch (e) { setError(errorText(e)); throw e; }
    finally { setBusy(false); }
  };
  if (questions?.length === 0) return null;
  return <section className="bk-questions" aria-label="待确认信息与可选回复">
    <Collapse items={[{ key: "questions", label: `待确认信息 · 可选回复${questions ? ` · ${questions.filter(q => !q.reply).length} 项未回复 · ${questions.filter(q => q.reply).length} 项已回复` : ""}`, children: <>
    <p>可以随时补充、修改或撤回。未回复不会阻塞分析和测试；已采用背景中的回复会用于后续对话与规划，正在执行的任务保持当前上下文。</p>
    {error && <Alert type="error" showIcon message={error} action={<Button disabled={busy} onClick={() => setRefresh(n => n + 1)}>刷新回复</Button>} />}
    {!questions && !error && <Spin />}
    {questions?.map(question => <Question key={question.id} value={question} busy={busy} save={save} />)}
    </> }]} />
  </section>;
}
