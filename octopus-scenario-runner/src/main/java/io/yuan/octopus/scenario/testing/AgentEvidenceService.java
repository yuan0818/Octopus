package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.util.*;
import org.springframework.stereotype.Service;

/** References server-owned, versioned evidence instead of copying client-supplied source text. */
@Service
public class AgentEvidenceService {
    public record Reference(String sessionId, String artifactId, String digest) {}
    private final AgentWorkspaceStore store;
    public AgentEvidenceService(AgentWorkspaceStore store) { this.store=store; }
    public ApiTestPlanningService.Result forFlow(TestingModel.Flow flow, List<TestingModel.Operation> operations) {
        for(var session:store.recentForEvidence()) {
            boolean related=session.draft!=null && flow.flowId().equals(session.draft.flow().flowId())
                    || session.baseline!=null && flow.flowId().equals(session.baseline.flowId());
            if(!related || session.context==null)continue;
            var reference=latest(session,session.context.repository());
            if(reference==null)continue;
            try {
                ApiTestPlanningService.Result result=null;
                for(var operation:operations)result=resolve(reference,operation);
                if(result!=null)return result;
            } catch(IllegalArgumentException stale) { /* Other flow versions use direct, versioned source lookup. */ }
        }
        return null;
    }
    static Reference latest(AgentWorkspaceModel.Session session, RepositoryPlanningContext.Scope scope) {
        if(scope==null)return null;
        for(var artifact:session.artifacts.reversed()) {
            if(!"CASES".equals(artifact.kind()))continue;
            var tree=GSON.toJsonTree(artifact.data());
            if(!tree.isJsonObject() || !tree.getAsJsonObject().has("testItems"))continue;
            var design=read(canonical(artifact.data()),ApiTestPlanningService.Result.class);
            if("DRAFT".equals(design.state()) && canonical(scope).equals(canonical(design.scope())))
                return new Reference(session.id,artifact.id(),hash(design));
        }
        return null;
    }
    public ApiTestPlanningService.Result resolve(Reference reference, TestingModel.Operation operation) {
        if(reference==null)return null;
        var session=store.get(reference.sessionId());
        var artifact=session.artifacts.stream().filter(a->a.id().equals(reference.artifactId()) && "CASES".equals(a.kind())).findFirst()
                .orElseThrow(()->new IllegalArgumentException("测试设计证据不存在，请重新选择来源"));
        var design=read(canonical(artifact.data()),ApiTestPlanningService.Result.class);
        require("DRAFT".equals(design.state()) && hash(design).equals(reference.digest()),"测试设计证据已变化，请重新补全");
        require(design.scope()!=null && !operation.implementations().isEmpty() && operation.implementations().stream().allMatch(impl->
                impl.commitId().equals(design.scope().commitId()) && impl.branch().equals(design.scope().branch())
                && design.sources().stream().anyMatch(source->source.projectId()==impl.projectId() && source.commitId().equals(impl.commitId()))),
                "测试设计证据与当前接口的仓库版本不一致");
        require(design.sources().stream().allMatch(source->source.commitId().equals(design.scope().commitId())),"测试设计包含其他版本的源码证据");
        return design;
    }
}
