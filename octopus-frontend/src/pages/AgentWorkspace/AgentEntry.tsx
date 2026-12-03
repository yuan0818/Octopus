import { Button } from 'antd';
import { RobotOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import type { AgentContext, BuiltinTask } from '../../api/agentWorkspace';
import type { Flow } from '../../api/businessTesting';
import { emptyAgentContext } from './workspaceModel';

export default function AgentEntry({ context, draft, label = '交给 Agent', goal, primary = false, task = null, disabled = false }: {
  context?: Partial<AgentContext>; draft?: Flow; label?: string; goal?: string; primary?: boolean; task?: BuiltinTask | null; disabled?: boolean;
}) {
  const navigate = useNavigate();
  return <Button disabled={disabled} type={primary ? 'primary' : 'default'} icon={<RobotOutlined />} onClick={() => navigate('/agent', {
    state: { context: { ...emptyAgentContext(), ...context }, draft, goal, task },
  })}>{label}</Button>;
}
