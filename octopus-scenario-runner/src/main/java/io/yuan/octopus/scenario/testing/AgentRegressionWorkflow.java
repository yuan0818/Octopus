package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.util.*;
import org.springframework.stereotype.Service;

/** Fixed regression stages reuse the impact analyzer and durable batch runner. */
@Service
public class AgentRegressionWorkflow {
    private final RepositoryCatalogClient catalog;
    private final BusinessTestImpactBridge impact;
    private final RegressionBatchService batches;
    public AgentRegressionWorkflow(RepositoryCatalogClient catalog,BusinessTestImpactBridge impact,RegressionBatchService batches) {
        this.catalog=catalog;this.impact=impact;this.batches=batches;
    }
    static void validate(Context c) {
        require(c.repository()!=null && c.repository().repositoryKey()!=null && !c.repository().repositoryKey().isBlank(),"请选择回归仓库");
        require(c.repository().branch()!=null && !c.repository().branch().isBlank(),"请选择回归分支");
        require(c.baseCommitId()!=null && c.baseCommitId().matches("[a-fA-F0-9]{40}") && c.repository().commitId()!=null && c.repository().commitId().matches("[a-fA-F0-9]{40}"),"请选择完整的基线与目标提交");
        require(!c.baseCommitId().equalsIgnoreCase(c.repository().commitId()),"基线与目标提交应不同");
        ProjectContextService.environment(c.environment());
    }
    RegressionBatchService.StartRequest prepare(Session s,Turn turn,Task task) {
        if(task.plan!=null && task.plan.action()==Action.RUN_REGRESSION) {
            var source=turn.tasks.stream().filter(t->t.plan.action()==Action.ANALYZE_IMPACT && "COMPLETED".equals(t.state) && t.regressionRequest!=null).findFirst()
                .orElseThrow(()->new IllegalArgumentException("请先完成本轮变更影响分析"));
            var r=source.regressionRequest;
            return new RegressionBatchService.StartRequest(r.projectIds(),r.branch(),r.baseCommitId(),r.targetCommitId(),r.environment(),r.timeoutSeconds(),r.initialContext(),r.secretEnvironmentNames(),"MANUAL",s.id,"agent:"+task.id,null);
        }
        var c=turn.context;validate(c);var r=c.repository();var repo=catalog.scope(r.repositoryKey());
        var modules=repo.modules().stream().filter(m->Objects.equals(m.branch(),r.branch()) || m.branches()!=null && m.branches().contains(r.branch()))
            .filter(m->r.modulePaths()==null || r.modulePaths().isEmpty() || r.modulePaths().contains(m.modulePath())).toList();
        require(r.modulePaths()==null || modules.stream().map(RepositoryCatalogClient.Module::modulePath).toList().containsAll(r.modulePaths()),"所选模块不属于此仓库分支");
        var ids=modules.stream().map(RepositoryCatalogClient.Module::projectId).distinct().sorted().toList();require(!ids.isEmpty(),"此分支没有可回归的已分析模块");
        var versions=catalog.versions(r.repositoryKey(),r.branch());
        for(String commit:List.of(c.baseCommitId(),r.commitId()))require(versions.stream().anyMatch(v->v.commitId().equalsIgnoreCase(commit) && v.projectIds().containsAll(ids)),"请先完成所选模块的基线与目标版本分析");
        return new RegressionBatchService.StartRequest(ids,r.branch(),c.baseCommitId(),r.commitId(),c.environment(),600L,Map.of(),Map.of(),"MANUAL",s.id,"agent:"+task.id,null);
    }
    BusinessTestImpactBridge.Impact analyze(RegressionBatchService.StartRequest request) {
        return impact.analyze(Map.of("projectIds",request.projectIds(),"branch",request.branch(),"baseCommitId",request.baseCommitId(),"targetCommitId",request.targetCommitId()));
    }
    RegressionBatchService.Summary run(Task task) {
        require(task.executionApproved && task.regressionRequest!=null,"请先确认回归范围与执行环境");
        return task.childId!=null?batches.get(task.childId):task.precisionSelection==null?batches.start(task.regressionRequest):batches.startFrozen(task.regressionRequest,task.precisionSelection);
    }
    RegressionBatchService.Summary observe(Turn turn) {
        var child=turn.tasks.stream().filter(t->t.plan.action()==Action.RUN_REGRESSION && t.childId!=null).findFirst().orElseThrow(()->new IllegalArgumentException("尚无已执行的回归批次"));
        return batches.get(child.childId);
    }
}
