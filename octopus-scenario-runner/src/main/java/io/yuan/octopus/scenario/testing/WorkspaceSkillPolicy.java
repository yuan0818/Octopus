package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.AgentCapability;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.util.*;

/** Enforces the saved skill contract independently of model instructions. */
final class WorkspaceSkillPolicy {
    static void context(AgentCapability skill,Context c,TestingModel.Flow flow) {
        skill.execution().validate();
        var builtin=Arrays.stream(BuiltinTask.values()).filter(t->t.name().equals(skill.id())).findFirst().orElse(null);
        AgentWorkspaceService.validateBuiltinContext(builtin,c,flow);
        for(String input:skill.execution().requiredContext()) {
            boolean valid=switch(input) {
                case "repository" -> c.repository()!=null && c.repository().repositoryKey()!=null && !c.repository().repositoryKey().isBlank()
                    && c.repository().branch()!=null && !c.repository().branch().isBlank() && c.repository().commitId()!=null && c.repository().commitId().matches("[a-fA-F0-9]{40}");
                case "reviewTarget" -> c.reviewTarget()!=null && c.reviewTarget().projectId()!=null && c.reviewTarget().projectId()>0 && c.reviewTarget().className()!=null && !c.reviewTarget().className().isBlank() && c.reviewTarget().methodName()!=null && !c.reviewTarget().methodName().isBlank();
                case "flow" -> flow!=null && !flow.nodes().isEmpty();
                case "savedFlow" -> c.flowId()!=null && c.flowRevision()!=null;
                case "scenario" -> c.scenarioId()!=null;
                case "run" -> c.runId()!=null;
                case "environment" -> c.environment()!=null && !c.environment().isBlank();
                case "baseCommit" -> c.baseCommitId()!=null && c.baseCommitId().matches("[a-fA-F0-9]{40}") && c.repository()!=null && !c.baseCommitId().equalsIgnoreCase(c.repository().commitId());
                default -> false;
            };
            require(valid,"任务「"+skill.name()+"」缺少任务上下文："+input);
        }
    }
    static Plan plan(AgentCapability skill,Plan plan) {
        var contract=skill.execution();contract.validate();
        require(contract.intent().equals(plan.intent()),"计划意图超出任务范围");
        require(plan.skillId()==null || skill.id().equals(plan.skillId()),"计划使用了其他任务");
        require(plan.tasks().size()<=contract.maxSteps(),"计划超过任务步骤预算");
        var actions=plan.tasks().stream().map(t->t.action().name()).toList();
        require(contract.allowedActions().containsAll(actions),"计划包含任务未授权的工具");
        if(!actions.isEmpty()) {
            require(actions.contains(contract.primaryAction()),"计划缺少任务的主要步骤");
            require(contract.workflow().isEmpty() || contract.workflow().equals(actions),"计划顺序与任务工作流不符");
            require(actions.stream().map(a->AgentCapability.tool(a).artifact()).toList().containsAll(contract.expectedArtifacts()),"计划未覆盖任务的预期产物");
            AgentCapability.validateOrder(actions);
        }
        return plan;
    }
    static void result(AgentCapability skill,Task task,AgentWorkspaceTools.Result result) {
        if(skill==null)return;
        require(skill.execution().allowedActions().contains(task.plan.action().name()),"工具超出已保存任务范围");
        if(!result.done() || result.needsInput())return;
        require(result.artifact()!=null && task.id.equals(result.artifact().id()) && result.artifact().kind().equals(AgentCapability.tool(task.plan.action().name()).artifact()),"工具未返回符合约定的产物，任务未通过验收");
    }
    static void finish(Session session,Turn turn) {
        if(turn.skill==null || turn.tasks.isEmpty())return;
        var ids=turn.tasks.stream().map(t->t.id).toList();
        var artifacts=session.artifacts.stream().filter(a->ids.contains(a.id())).map(Artifact::kind).toList();
        require(artifacts.containsAll(turn.skill.execution().expectedArtifacts()),"本轮缺少任务要求的产物，任务未通过验收");
    }
}
