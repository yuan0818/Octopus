import { useRef, useState, type ReactNode } from 'react';
import { Button, Input, Popover } from 'antd';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { CloseOutlined } from '@ant-design/icons';
import type { BuiltinTask } from '../../api/agentWorkspace';
import { filterBuiltinTasks, removeTaskMention, taskMentionAt, type TaskMention } from './builtinTasks';

interface Props {
  value: string; onChange: (value: string) => void; disabled: boolean; onSend: () => void;
  task: BuiltinTask | null; onTaskChange: (task: BuiltinTask | null) => void;
  tasks: {id: BuiltinTask; label: string; description: string; keywords: string}[];
  actions: ReactNode; sendAction: ReactNode; contextSummary: ReactNode;
}
export default function TaskComposer({ value, onChange, disabled, onSend, task, onTaskChange, actions, sendAction, contextSummary, tasks }: Props) {
  const input = useRef<TextAreaRef>(null);
  const [open, setOpen] = useState(false);
  const [mention, setMention] = useState<TaskMention | null>(null);
  const [active, setActive] = useState(0);
  const choices = filterBuiltinTasks(mention?.query || '', tasks);
  const updateMention = (text: string, caret: number) => {
    const next = taskMentionAt(text, caret); setMention(next); setOpen(!!next); setActive(0);
  };
  const selectTask = (id: BuiltinTask) => {
    onTaskChange(id); onChange(removeTaskMention(value, mention)); setOpen(false); setMention(null);
    requestAnimationFrame(() => {
      input.current?.focus();
      if (mention) input.current?.resizableTextArea?.textArea.setSelectionRange(mention.start, mention.start);
    });
  };
  const picker = <div className="aw-task-picker">
    <header><strong>选择任务</strong><span>↑ ↓ 选择 · Enter 确认 · Esc 关闭</span></header>
    <div role="listbox" id="aw-builtin-options" aria-label="任务">
      {choices.map((choice, index) => <button type="button" role="option" id={`aw-builtin-${index}`} aria-selected={index === active} tabIndex={-1} key={choice.id}
        className={index === active ? 'is-active' : ''} onMouseDown={e => e.preventDefault()} onMouseEnter={() => setActive(index)} onClick={() => selectTask(choice.id)}>
        <span>@{choice.label}</span><small>{choice.description}</small>
      </button>)}
      {!choices.length && <p>没有匹配的任务。按 Esc 可继续输入普通消息。</p>}
    </div>
    <footer>每轮选择一个任务，也可以直接用自然语言描述目标。</footer>
  </div>;
  return <Popover open={open && !disabled} trigger={[]} placement="topLeft" content={picker} classNames={{ root: 'aw-task-popover' }}>
    <div className="aw-input">
      {(task || contextSummary) && <div className="aw-composer-context">
        {task && <span className="aw-selected-task">@{tasks.find(t=>t.id===task)?.label || task}<button type="button" disabled={disabled} aria-label="移除任务" onClick={() => onTaskChange(null)}><CloseOutlined /></button></span>}
        {contextSummary}
      </div>}
      <Input.TextArea ref={input} aria-label="Agent 消息" aria-autocomplete="list" aria-controls={open ? 'aw-builtin-options' : undefined}
        aria-activedescendant={open && choices.length ? `aw-builtin-${active}` : undefined}
        variant="borderless" value={value} disabled={disabled} maxLength={12000} autoSize={{ minRows: 3, maxRows: 7 }}
        placeholder={task ? '补充任务目标或约束，也可以直接发送…' : '描述目标，输入 @ 选择任务，或上传参考文件…'}
        onChange={e => { onChange(e.target.value); updateMention(e.target.value, e.target.selectionStart); }}
        onClick={e => updateMention(value, e.currentTarget.selectionStart)} onBlur={() => setOpen(false)}
        onKeyDown={e => {
          if (e.nativeEvent.isComposing || e.keyCode === 229) return;
          if (open) {
            if (e.key === 'Escape') { e.preventDefault(); setOpen(false); return; }
            if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
              e.preventDefault(); if (choices.length) { const next = (active + (e.key === 'ArrowDown' ? 1 : -1) + choices.length) % choices.length; setActive(next); document.getElementById(`aw-builtin-${next}`)?.scrollIntoView({ block: 'nearest' }); } return;
            }
            if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); if (choices[active]) selectTask(choices[active].id); return; }
          }
          if (e.key === 'Escape') return;
          if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); onSend(); }
          if (['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) setOpen(false);
        }} />
      <div className="aw-compose-actions"><div className="aw-compose-tools">{actions}
        <Button type="text" disabled={disabled} aria-label="选择任务" aria-expanded={open} aria-controls="aw-builtin-options" onClick={() => { const caret = input.current?.resizableTextArea?.textArea.selectionStart ?? value.length; input.current?.focus(); setMention(taskMentionAt(value, caret)); setActive(0); setOpen(true); }}>@ 任务</Button>
      </div><span className="aw-send-hint">Enter 发送 · Shift+Enter 换行</span>{sendAction}</div>
    </div>
  </Popover>;
}
