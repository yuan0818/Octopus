import type { Flow } from '../../api/businessTesting';
import type { ContextScope } from '../../api/projectContext';
import AgentEntry from '../AgentWorkspace/AgentEntry';

/** Contextual entry into the one durable workspace, for new and existing flows alike. */
export default function OrderedFlowPlanner({ flow, initialScope }: { flow: Flow; initialScope?: ContextScope }) {
  return <AgentEntry draft={flow} context={{ repository: initialScope?.repositoryKey ? initialScope : null,
    flowId: flow.nodes.length ? flow.flowId : null, flowRevision: flow.nodes.length ? flow.revision : null }}
    task={flow.nodes.length ? "EVOLVE_FLOW" : "CREATE_FLOW"} label="交给 Agent" goal={flow.nodes.length ? '请检查这条链路，结合目标版本分析需要调整或补全的内容。' : undefined} />;
}
