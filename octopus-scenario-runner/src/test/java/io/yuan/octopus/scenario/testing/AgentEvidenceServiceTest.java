package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AgentEvidenceServiceTest {
    final AgentWorkspaceStore store=mock(AgentWorkspaceStore.class);
    final AgentEvidenceService service=new AgentEvidenceService(store);
    final String commit="a".repeat(40);
    final RepositoryPlanningContext.Scope scope=new RepositoryPlanningContext.Scope("repo",List.of(),"main",commit);
    final AgentWorkspaceModel.Session session=new AgentWorkspaceModel.Session();
    AgentEvidenceServiceTest() {
        session.id="session";
        var design=new ApiTestPlanningService.Result("DRAFT","已查询服务实现",scope,List.of(),List.of(),List.of(
                new RepositoryCatalogClient.SourceEvidence("source-1",7,commit,"Service.java",1,10,"SOURCE_FILE","return task;",false)),List.of());
        session.artifacts.add(new AgentWorkspaceModel.Artifact("design","CASES","测试设计",design,"now"));
        when(store.get(session.id)).thenReturn(session);
    }
    TestingModel.Operation operation(String version,long project) {
        var base=TestingFixtures.login();
        return new TestingModel.Operation(base.operationId(),base.revision(),base.system(),base.service(),base.method(),base.path(),base.inputs(),
                base.requestSchema(),base.responseSchema(),List.of(new TestingModel.Implementation(project,"main",version,"Controller.login()")),base.source(),base.requiresCapabilities(),base.securityProfile());
    }
    @Test void readsOnlyStoredEvidenceFromMatchingVersionAndKeepsReferenceAcrossCheckpointSerialization() {
        var reference=AgentEvidenceService.latest(session,scope);
        var design=service.resolve(reference,operation(commit,7));
        assertEquals("return task;",design.sources().getFirst().text());
        var request=new FlowChainService.Request("source_design_123456",TestingFixtures.flow(),"test","补全","model",Map.of(),reference);
        var restored=read(canonical(new FlowChainService.Run(request)),FlowChainService.Run.class);
        assertEquals(reference,restored.request.evidence());
    }
    @Test void rejectsChangedEvidenceOtherCommitsAndUnrelatedProjects() {
        var reference=AgentEvidenceService.latest(session,scope);
        assertThrows(IllegalArgumentException.class,()->service.resolve(new AgentEvidenceService.Reference("session","design","stale"),operation(commit,7)));
        assertThrows(IllegalArgumentException.class,()->service.resolve(reference,operation("b".repeat(40),7)));
        assertThrows(IllegalArgumentException.class,()->service.resolve(reference,operation(commit,8)));
        assertNull(AgentEvidenceService.latest(session,new RepositoryPlanningContext.Scope("other",List.of(),"main",commit)));
    }
    @Test void generationFindsOnlyRelatedFlowDesignAtItsExactCodeVersion() {
        session.baseline=TestingFixtures.flow();
        session.context=new AgentWorkspaceModel.Context(scope,null,null,null,null,"test",null);
        when(store.recentForEvidence()).thenReturn(List.of(session));
        assertNotNull(service.forFlow(session.baseline,List.of(operation(commit,7))));
        assertNull(service.forFlow(session.baseline,List.of(operation("b".repeat(40),7))));
        var f=session.baseline;
        var unrelated=new TestingModel.Flow("another-flow",f.revision(),f.name(),f.initialContext(),f.nodes(),f.dependencies(),f.stateModels(),f.testPoints(),f.steps(),f.cleanup());
        assertNull(service.forFlow(unrelated,List.of(operation(commit,7))));
    }
}
