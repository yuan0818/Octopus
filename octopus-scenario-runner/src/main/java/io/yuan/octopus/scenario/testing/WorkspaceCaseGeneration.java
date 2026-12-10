package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.AgentCapability;
import java.util.*;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** The public task owns the hand-offs; old persisted capability snapshots keep their old workflow. */
final class WorkspaceCaseGeneration {
    static boolean unified(AgentCapability skill) {
        return skill != null && "GENERATE_CASES".equals(skill.id()) && skill.revision() >= 7;
    }

    static Plan arrange(Session session, Turn turn, Plan proposed) {
        if (!unified(turn.skill) || proposed.tasks().isEmpty()) return proposed;
        var flow = session.draft == null ? session.baseline : session.draft.flow();
        boolean create = flow == null || flow.nodes().isEmpty();
        var selected = new EnumMap<Action, TaskPlan>(Action.class);
        for (var task : proposed.tasks()) {
            require(turn.skill.execution().allowedActions().contains(task.action().name()), "生成用例计划包含未授权工具");
            require(selected.put(task.action(), task) == null, "生成用例计划包含重复阶段");
        }
        boolean plan = create || selected.containsKey(Action.PLAN_FLOW);
        var tasks = new ArrayList<TaskPlan>();
        if (turn.skill.revision() >= 8)
            tasks.add(stage(selected, Action.GENERATE_API_DOCS, "先检查目标 API 契约版本，缺失或过期时从源码生成文档", turn.goal));
        if (turn.context.repository() != null && (turn.skill.revision()>=9 || plan || selected.containsKey(Action.DESIGN_CASES)))
            tasks.add(stage(selected, Action.DESIGN_CASES, "读取目标版本的 API 实现，设计有源码依据的测试", turn.goal));
        if (plan) tasks.add(stage(selected, Action.PLAN_FLOW, "根据测试设计规划或调整业务步骤，保留已有人工配置", turn.goal));
        if (turn.context.environment() != null && !turn.context.environment().isBlank()
                && (plan || selected.containsKey(Action.FILL_FLOW)))
            tasks.add(stage(selected, Action.FILL_FLOW, "补齐参数传递和有依据的预期，保留人工绑定与断言", turn.goal));
        tasks.add(stage(selected, Action.GENERATE_CASES, "基于当前草稿生成正常、异常和边界用例候选", turn.goal));
        tasks.add(stage(selected, Action.CHECK_FLOW, "检查最终草稿并列出执行前缺口", turn.goal));
        return new Plan(proposed.intent(), proposed.reply(), tasks, proposed.memorySuggestions(), proposed.skillId(), proposed.projectMemories());
    }

    private static TaskPlan stage(Map<Action,TaskPlan> selected, Action action, String reason, String goal) {
        return selected.getOrDefault(action, new TaskPlan(action, goal.substring(0, Math.min(2000, goal.length())), reason));
    }
}
