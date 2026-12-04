package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;

class ApiDocumentationGenerationTest {
    final BusinessKnowledgeStore knowledge=mock(BusinessKnowledgeStore.class);
    final RepositoryPlanningContext repositories=mock(RepositoryPlanningContext.class);
    final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    final ApiContractSnapshotStore snapshots=mock(ApiContractSnapshotStore.class);
    final ApiDocumentationService service=new ApiDocumentationService(knowledge,repositories,catalog,snapshots,new IrValidator(new CapabilityRegistry()));
    @Test void generationPublishesExactlyTheVersionedContractUsedByPlanningAndPreservesEvidenceAndPartialFields() {
        var impl=new Implementation(1,"main","a".repeat(40),"app.Api.get():String");
        var original=CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,impl.branch(),impl.commitId(),impl.signature(),"GET","/test"),"app","api");
        var contract=new RepositoryCatalogClient.Contract(1,impl.branch(),impl.commitId(),impl.signature(),"GET","/test",Map.of(),Map.of("type","object"),
                Map.of("202",Map.of("type","object","properties",Map.of("task",Map.of("x-octopus-unresolved",true)))),List.of("task 的具体结构无法解析"));
        var evidence=new RepositoryCatalogClient.SourceEvidence("entry",1,impl.commitId(),"Api.java",1,3,"ENTRY_METHOD","@ResponseStatus(ACCEPTED)",false);
        var context=new RepositoryCatalogClient.SourceContext(contract,List.of(evidence),List.of());
        var snapshot=new ApiContractSnapshotStore.Snapshot(ApiContractSnapshotStore.key(impl,"GET","/test"),1,hash(context),context);
        when(catalog.contractSnapshot(any(),anyString(),anyString())).thenReturn(snapshot);
        when(knowledge.operation(original.ref())).thenReturn(original); when(knowledge.saveOperation(any())).thenAnswer(i->i.getArgument(0));
        when(snapshots.saveDocument(any())).thenAnswer(i->i.getArgument(0));
        var document=service.generate(new ApiDocumentationService.GenerateRequest(null,List.of(original.ref())));
        var entry=document.entries().getFirst();
        assertEquals("PARTIAL",entry.status()); assertEquals(List.of(evidence),entry.sources());
        assertEquals(snapshot.digest(),entry.snapshotDigest()); assertEquals(contract.responseSchema(),entry.operation().responseSchema());
        assertEquals(CodeOperationFactory.withContract(original,contract),entry.operation());
        assertEquals(ApiDocumentationService.exportContracts("app/api",List.of(entry.operation())),document.documents().get("app/api"));
        assertEquals(document.digest(),ApiDocumentationService.digest(read(canonical(document),ApiDocumentationService.Generated.class)));
        assertEquals(document,service.generate(new ApiDocumentationService.GenerateRequest(null,List.of(original.ref()))));
        verify(knowledge,never()).saveDraft(any());
    }
    @Test void generatedDocumentPersistsExplorationAlongsideLiteralContractsAndExportsConditions() {
        var operation=TestingFixtures.login();var scope=new RepositoryPlanningContext.Scope("repo",List.of("api"),"main","a".repeat(40));
        service.exploration=mock(ApiDocumentationExploration.class);
        var report=new ApiDocumentationExploration.Report("PARTIAL","发现 Gateway 规则",scope,
                List.of(new ApiDocumentationExploration.Finding("签名","X-Signature 校验","仅网关访问路径生效",List.of(operation.ref()),List.of("S1"))),List.of("部署启用条件未确认"),
                List.of(new RepositoryCatalogClient.SourceEvidence("S1",2,scope.commitId(),"gateway/Policy.java",10,20,"SOURCE_LINES","class Policy {}",false)),List.of());
        when(knowledge.operation(operation.ref())).thenReturn(operation);when(knowledge.saveOperation(any())).thenAnswer(i->i.getArgument(0));when(snapshots.saveDocument(any())).thenAnswer(i->i.getArgument(0));
        when(service.exploration.investigate(eq(scope),anyList(),eq("文档"),isNull(),any(),isNull(),anyList())).thenReturn(report);
        var document=service.generate(new ApiDocumentationService.GenerateRequest(null,List.of(operation.ref()),null,"文档",scope));
        assertEquals(operation,document.entries().getFirst().operation());assertEquals(report,document.exploration());assertFalse(document.warnings().isEmpty());
        var openApi=document.documents().get("account/auth").openApi();assertEquals(ApiDocumentationService.exportContracts("account/auth",List.of(operation)).openApi().get("paths"),openApi.get("paths"));
        assertTrue(canonical(openApi.get("x-octopus-repository-exploration")).contains("仅网关访问路径生效"));
        assertEquals(document.digest(),ApiDocumentationService.digest(read(canonical(document),ApiDocumentationService.Generated.class)));
        verify(knowledge,never()).saveDraft(any());
    }
    @Test void absentOrAmbiguousScopeAndMissingManualContractsCannotClaimDocumentationSuccess() {
        assertThrows(IllegalArgumentException.class,()->service.generate(new ApiDocumentationService.GenerateRequest(null,List.of())));
        var scope=new RepositoryPlanningContext.Scope("repo",List.of(),"main","a".repeat(40));
        assertThrows(IllegalArgumentException.class,()->service.generate(new ApiDocumentationService.GenerateRequest(scope,List.of("api@1"))));
        verifyNoInteractions(catalog,snapshots,knowledge);
    }
    @Test void oneMissingSourceDoesNotBlockOtherContractsOrTheInvestigation() {
        var valid=TestingFixtures.login();
        var absent=CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,"main","a".repeat(40),"Missing.api():String","GET","/missing"),"app","api");
        var scope=new RepositoryPlanningContext.Scope("repo",List.of("api"),"main","a".repeat(40));
        when(knowledge.operation(valid.ref())).thenReturn(valid);when(knowledge.operation(absent.ref())).thenReturn(absent);
        when(catalog.contractSnapshot(any(),eq("GET"),eq("/missing"))).thenThrow(new SourceToolIssue("CONTRACT_SOURCE_MISSING","GET /missing",false,"源码不存在于提交",List.of("SEARCH_TEXT")));
        when(knowledge.saveOperation(any())).thenAnswer(i->i.getArgument(0));when(snapshots.saveDocument(any())).thenAnswer(i->i.getArgument(0));
        service.exploration=mock(ApiDocumentationExploration.class);
        when(service.exploration.investigate(eq(scope),anyList(),any(),any(),any(),any(),anyList())).thenReturn(new ApiDocumentationExploration.Report("PARTIAL","已定位缺口",scope,List.of(),List.of("需更新索引"),List.of(),List.of()));
        var result=service.generate(new ApiDocumentationService.GenerateRequest(null,List.of(absent.ref(),valid.ref()),null,"docs",scope));
        assertEquals(2,result.entries().size());assertEquals(1,result.entries().stream().filter(e->e.failure()!=null).count());
        assertTrue(result.documents().containsKey("account/auth"));assertFalse(result.documents().containsKey("app/api"));
        verify(knowledge,never()).saveOperation(absent);verify(service.exploration).investigate(eq(scope),anyList(),eq("docs"),isNull(),any(),isNull(),argThat(g->g.size()==1));
    }

}
