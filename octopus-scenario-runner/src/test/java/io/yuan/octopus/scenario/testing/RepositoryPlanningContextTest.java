package io.yuan.octopus.scenario.testing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class RepositoryPlanningContextTest {
    private static final String COMMIT="a".repeat(40);
    private final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    @org.junit.jupiter.api.BeforeEach void retainUndocumentedOperations() { when(catalog.documented(any())).thenAnswer(i -> i.getArgument(0)); }
    private final RepositoryAnalysisService analysis=mock(RepositoryAnalysisService.class);
    private final RepositoryPlanningContext context=new RepositoryPlanningContext(catalog,analysis);
    private final RepositoryPlanningContext.Scope selected=new RepositoryPlanningContext.Scope("repo:orders",null,"main",COMMIT);
    private RepositoryCatalogClient.Module module(long id,String path,String branch) {
        return new RepositoryCatalogClient.Module(id,path,path,branch,List.of("main","dev"));
    }
    private RepositoryCatalogClient.Endpoint endpoint(long id,String branch,String commit,String method,String path) {
        return new RepositoryCatalogClient.Endpoint(id,branch,commit,"OrderController."+path,method,path);
    }
    private void repository(List<RepositoryCatalogClient.Module> modules,List<Long> available,List<RepositoryCatalogClient.Endpoint> endpoints) {
        when(catalog.scope(selected.repositoryKey())).thenReturn(new RepositoryCatalogClient.Scope(selected.repositoryKey(),"Orders","/orders",modules));
        when(catalog.versions(selected.repositoryKey(),"main")).thenReturn(List.of(new RepositoryCatalogClient.Version(COMMIT,available,List.of())));
        when(catalog.endpoints("main",COMMIT)).thenReturn(endpoints);
    }
    @Test void explicitModuleSelectionWinsAndExactGoalNamesNarrowOnlyTargets() {
        repository(List.of(module(1,"api","main"),module(2,"gateway","main")),List.of(1L,2L),List.of());
        var focused=RepositoryPlanningContext.focus(catalog,selected,"分析 api 的接口契约");
        assertEquals(List.of("api"),focused.modulePaths());assertEquals(COMMIT,focused.commitId());
        assertEquals(selected,RepositoryPlanningContext.focus(catalog,selected,"分析 apis 和 unrelated-api"));
        assertEquals(focused,RepositoryPlanningContext.focus(catalog,focused,"同时探索 gateway 的 Filter"));
        verify(catalog,never()).inventory(any(),any(),any(),any());
    }
    @Test void discoversOnlyTheSelectedRepositoryBranchCommitAndAnalyzedModules() {
        repository(List.of(module(1,"orders","main"),module(2,"payments","main"),module(3,"orders","dev")),List.of(1L),List.of(
            endpoint(1,"main",COMMIT,"POST","/orders"), endpoint(2,"main",COMMIT,"POST","/payments"),
            endpoint(3,"main",COMMIT,"POST","/wrong-project-branch"), endpoint(99,"main",COMMIT,"GET","/other-repo"),
            endpoint(1,"dev",COMMIT,"GET","/wrong-branch"), endpoint(1,"main","b".repeat(40),"GET","/wrong-commit"),
            endpoint(1,"main",COMMIT,"*","/ambiguous")));
        var result=context.resolve(selected,"下单",Set.of());
        assertEquals(List.of("/orders"),result.operations().stream().map(TestingModel.Operation::path).toList());
        assertEquals(1,result.summary().totalOperations());
        assertTrue(result.summary().warnings().stream().anyMatch(w->w.contains("payments")));
        assertTrue(result.summary().warnings().stream().anyMatch(w->w.contains("HTTP 方法")));
        assertFalse(result.summary().hasAdoptedBackground());
        assertEquals(COMMIT,result.operations().getFirst().implementations().getFirst().commitId());
    }
    @Test void optionalModuleScopeNarrowsDiscoveryAndRejectsForeignModulesAndVersions() {
        repository(List.of(module(1,"orders","main"),module(2,"payments","main")),List.of(1L,2L),List.of(
            endpoint(1,"main",COMMIT,"POST","/orders"),endpoint(2,"main",COMMIT,"GET","/payments")));
        var narrowed=new RepositoryPlanningContext.Scope(selected.repositoryKey(),List.of("payments"),"main",COMMIT);
        assertEquals(List.of("/payments"),context.resolve(narrowed,"支付",Set.of()).operations().stream().map(TestingModel.Operation::path).toList());
        for(var invalid:List.of(new RepositoryPlanningContext.Scope(selected.repositoryKey(),List.of("foreign"),"main",COMMIT),
                new RepositoryPlanningContext.Scope(selected.repositoryKey(),null,"dev",COMMIT),
                new RepositoryPlanningContext.Scope(selected.repositoryKey(),null,"main","b".repeat(40)),
                new RepositoryPlanningContext.Scope(selected.repositoryKey(),null,"main","")))
            assertThrows(IllegalArgumentException.class,()->context.resolve(invalid,"目标",Set.of()));
    }
    @Test void localRepositoryCanUseAnAnalyzedHistoricalBranch() {
        var local=new RepositoryPlanningContext.Scope("local:/orders",null,"main",COMMIT);
        when(catalog.scope(local.repositoryKey())).thenReturn(new RepositoryCatalogClient.Scope(local.repositoryKey(),"Orders","/orders",List.of(module(1,"orders","dev"))));
        when(catalog.versions(local.repositoryKey(),"main")).thenReturn(List.of(new RepositoryCatalogClient.Version(COMMIT,List.of(1L),List.of())));
        when(catalog.endpoints("main",COMMIT)).thenReturn(List.of(endpoint(1,"main",COMMIT,"GET","/orders")));
        assertEquals(1,context.resolve(local,"订单",Set.of()).operations().size());
    }
    private RepositoryAnalysisService.AdoptedBackground background(String commit) {
        var request=new RepositoryAnalysisService.Request(selected.repositoryKey(),"main",commit,null,null);
        var report=new RepositoryAnalysisService.Report("下单需要先登录",List.of(),List.of(),List.of());
        return new RepositoryAnalysisService.AdoptedBackground(new RepositoryAnalysisService.View("analysis-id","READY",request,"model","now","now",report,List.of(),List.of(),null),"now");
    }
    @Test void includesOnlyAdoptedBackgroundForTheSameCodeVersion() {
        repository(List.of(module(1,"orders","main")),List.of(1L),List.of(endpoint(1,"main",COMMIT,"GET","/orders")));
        when(analysis.adopted(any())).thenReturn(background(COMMIT));
        var result=context.resolve(selected,"订单",Set.of());
        assertTrue(result.summary().hasAdoptedBackground());assertTrue(result.facts().containsKey("adoptedBackground"));
        verify(analysis).adopted(argThat(r->r.repositoryKey().equals(selected.repositoryKey()) && r.branch().equals("main") && r.commitId().equals(COMMIT)));
        when(analysis.adopted(any())).thenReturn(background("b".repeat(40)));
        assertThrows(IllegalArgumentException.class,()->context.resolve(selected,"订单",Set.of()));
    }
    @Test void largeRepositoriesKeepRelevantApisAndPriorDraftApisWithVisibleCoverageLimit() {
        var endpoints=new ArrayList<RepositoryCatalogClient.Endpoint>();
        for(int i=0;i<301;i++) endpoints.add(endpoint(1,"main",COMMIT,"GET","/unrelated/"+i));
        endpoints.add(endpoint(1,"main",COMMIT,"POST","/inventory/reserve"));
        repository(List.of(module(1,"orders","main")),List.of(1L),endpoints);
        var prior=CodeOperationFactory.create(endpoints.getFirst(),"Orders","orders").ref();
        var result=context.resolve(selected,"inventory reserve",Set.of(prior));
        assertEquals(302,result.summary().totalOperations());assertEquals(300,result.operations().size());
        assertEquals(prior,result.operations().getFirst().ref());
        assertTrue(result.operations().stream().anyMatch(o->o.path().equals("/inventory/reserve")));
        assertTrue(result.summary().warnings().stream().anyMatch(w->w.contains("302") && w.contains("300")));
    }
    @Test void unanalyzedVersionCannotClaimApiCoverage() {
        repository(List.of(module(1,"orders","main")),List.of(),List.of(endpoint(1,"main",COMMIT,"GET","/orders")));
        var result=context.resolve(selected,"订单",Set.of());
        assertTrue(result.operations().isEmpty());
        assertTrue(result.summary().warnings().stream().anyMatch(w->w.contains("尚未发现")));
    }
    @Test void requirementsResolveAgainstTheDocumentedApiVersionRatherThanRawCodeReference() {
        repository(List.of(module(1,"orders","main")),List.of(1L),List.of(endpoint(1,"main",COMMIT,"GET","/orders")));
        var documented=DatastoreDesignTest.operation();
        when(catalog.documented(any())).thenReturn(documented);
        var requirements=mock(RequirementStore.class);
        org.springframework.test.util.ReflectionTestUtils.setField(context,"requirements",requirements);
        var snapshot=Requirements.Snapshot.empty(selected);
        when(requirements.snapshot(selected,Set.of(documented.ref()))).thenReturn(snapshot);
        var result=context.resolve(selected,"订单",Set.of());
        assertSame(snapshot,result.facts().get("requirements"));
        verify(requirements).snapshot(selected,Set.of(documented.ref()));
    }
}
