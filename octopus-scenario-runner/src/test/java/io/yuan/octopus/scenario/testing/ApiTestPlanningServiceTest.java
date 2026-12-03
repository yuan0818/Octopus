package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class ApiTestPlanningServiceTest {
    final RepositoryPlanningContext repositories=mock(RepositoryPlanningContext.class);
    final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    final FlowModelClient model=mock(FlowModelClient.class);
    final ApiTestPlanningService service=new ApiTestPlanningService(repositories,catalog,model);
    final String commit="a".repeat(40);
    final RepositoryPlanningContext.Scope scope=new RepositoryPlanningContext.Scope("repo:1",List.of("api"),"main",commit);
    final TestingModel.Operation operation=CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,"main",commit,"app.Api.local():app.Task","POST","/api/analysis/local"),"app","api");
    RepositoryCatalogClient.SourceEvidence evidence(String id,String file,String version) {return new RepositoryCatalogClient.SourceEvidence(id,1,version,file,1,20,"REPOSITORY_CODE","class Service { void local() { validatePath(); persist(); } }",false);}
    ApiTestPlanningService.Decision done(String evidence) {
        return new ApiTestPlanningService.Decision("DONE",List.of(),List.of(),"已依据实现生成测试设计，尚未执行",List.of(new ApiTestPlanningService.Item("T01","越界路径拒绝","ERROR",List.of("路径越界"),List.of("提交路径"),List.of("拒绝且不创建任务"),List.of(evidence),"INTEGRATION",List.of("允许的路径配置"))),List.of());
    }
    void setup() {
        when(repositories.resolve(any(),anyString(),anySet())).thenReturn(new RepositoryPlanningContext.Resolved(List.of(operation),Map.of(),null));
        when(catalog.inventory("repo:1","main",commit,null)).thenReturn(new RepositoryCatalogClient.Inventory("repo:1","app","main",commit,null,
                List.of(new RepositoryCatalogClient.Module(1,"api","api","main",List.of("main"))),List.of("api/Service.java"),List.of()));
        var c=new RepositoryCatalogClient.Contract(1,"main",commit,operation.implementations().getFirst().signature(),"POST","/api/analysis/local",Map.of(),Map.of(),Map.of(),List.of());
        when(catalog.sourceContext(any(),anyString(),anyString())).thenReturn(new RepositoryCatalogClient.SourceContext(c,List.of(evidence("entry","api/Api.java",commit)),List.of()));
    }
    @Test void automaticallyReadsNamedApiThenFollowsModelRequestedImplementationBeforeDesigningTests() {
        setup();
        when(catalog.readFiles(any(),eq(List.of("api/Service.java")))).thenReturn(List.of(evidence("service","api/Service.java",commit)));
        when(model.apiTestPlan(any(),anyMap(),any())).thenAnswer(i->{
            Map<String,Object> c=i.getArgument(1);
            var sources=(List<RepositoryCatalogClient.SourceEvidence>)c.get("sources");
            assertTrue(sources.stream().anyMatch(s->s.id().equals("entry")));
            var d=sources.size()==1?new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("api/Service.java"),"读取被委托的服务",List.of(),List.of()):done("service");
            return new FlowModelClient.Response(canonical(d),"fixture");
        });
        var result=service.generate(scope,"/api/analysis/local 生成测试用例",null,List.of());
        assertEquals("DRAFT",result.state());assertEquals(2,result.reads().size());assertEquals(2,result.sources().size());
        assertEquals(List.of("service"),result.testItems().getFirst().evidenceIds());
        verify(catalog).readFiles(any(),eq(List.of("api/Service.java")));
    }
    @Test void rejectsCrossVersionEvidenceBeforeCallingModel() {
        setup();var c=new RepositoryCatalogClient.Contract(1,"main",commit,operation.implementations().getFirst().signature(),"POST","/api/analysis/local",Map.of(),Map.of(),Map.of(),List.of());
        when(catalog.sourceContext(any(),anyString(),anyString())).thenReturn(new RepositoryCatalogClient.SourceContext(c,List.of(evidence("entry","api/Api.java","b".repeat(40))),List.of()));
        assertThrows(IllegalArgumentException.class,()->service.generate(scope,"/api/analysis/local",null,List.of()));verifyNoInteractions(model);
    }
    @Test void rejectsInventedEvidenceAndFilesWithoutReadingThem() {
        setup();when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(done("invented")),"fixture"));
        assertThrows(IllegalArgumentException.class,()->service.generate(scope,"/api/analysis/local",null,List.of()));
        verify(catalog,never()).readFiles(any(),any());
        reset(model);
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("../secret"),"read",List.of(),List.of())),"fixture"));
        assertThrows(RuntimeException.class,()->service.generate(scope,"/api/analysis/local",null,List.of()));verify(catalog,never()).readFiles(any(),any());
    }
    @Test void routeMatchingDoesNotPreloadAPrefixApi() {
        assertTrue(ApiTestPlanningService.mentionsRoute("请测试 `/api/analysis/local` 接口","/api/analysis/local"));
        assertFalse(ApiTestPlanningService.mentionsRoute("/api/analysis/local","/api/analysis"));
    }
    @Test void searchesRepositoryFilesBeforeReadingAndKeepsLargeEvidenceOutOfModelPacket() {
        setup();when(catalog.readFiles(any(),anyList())).thenReturn(List.of(evidence("service","api/Service.java",commit)));
        var search=new ApiTestPlanningService.Decision("SEARCH_FILES",List.of(),List.of("Service.java"),"定位服务",List.of(),List.of());
        var read=new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("api/Service.java"),"读取实现",List.of(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(search),"fixture"),
                new FlowModelClient.Response(canonical(read),"fixture"),new FlowModelClient.Response(canonical(done("service")),"fixture"));
        var result=service.generate(scope,"/api/analysis/local",null,List.of());
        assertEquals(List.of("READ_API","SEARCH_FILES","READ_FILES"),result.reads().stream().map(ApiTestPlanningService.ReadEvent::action).toList());
        var original=new RepositoryCatalogClient.SourceEvidence("big",1,commit,"Service.java",1,4000,"REPOSITORY_CODE","x".repeat(210000),false);
        var context=new LinkedHashMap<String,Object>();context.put("sources",List.of(original));context.put("catalog","a".repeat(40000));
        ApiTestPlanningService.fitContext(context);
        assertTrue(canonical(context).length()<220000);
        var compact=((List<RepositoryCatalogClient.SourceEvidence>)context.get("sources")).getFirst();
        assertTrue(compact.truncated());assertEquals(original.id(),compact.id());assertFalse(original.truncated());assertEquals(210000,original.text().length());
    }
    @Test void cannotInventEvidenceEvenWhenJsonAndOtherFieldsAreValid() {
        assertThrows(IllegalArgumentException.class,()->ApiTestPlanningService.validate(done("fake"),Set.of("real"),true));
        assertDoesNotThrow(()->ApiTestPlanningService.validate(done("real"),Set.of("real"),true));
    }
    @Test void resumesFromSavedEvidenceWithoutReadingImplementationAgain() {
        setup();when(catalog.readFiles(any(),anyList())).thenReturn(List.of(evidence("service","api/Service.java",commit)));
        var request=new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("/workspace/api/Service.java"),"read",List.of(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(request),"fixture"))
                .thenThrow(new FlowFailure(FlowFailure.Code.MODEL_TIMEOUT));
        var checkpoints=new ArrayList<ApiTestPlanningService.Result>();
        assertThrows(FlowFailure.class,()->service.generate(scope,"/api/analysis/local",null,List.of(),Map.of(),null,checkpoints::add));
        assertEquals(2,checkpoints.getLast().sources().size());
        reset(model);when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(done("service")),"fixture"));
        var result=service.generate(scope,"/api/analysis/local",null,List.of(),Map.of(),checkpoints.getLast(),r->{});
        assertEquals("DRAFT",result.state());assertEquals(2,result.reads().size());
        verify(catalog,times(1)).readFiles(any(),anyList());
        assertNull(ApiTestPlanningService.resolveFile("../Service.java",List.of("api/Service.java")));
        assertNull(ApiTestPlanningService.resolveFile("Service.java",List.of("api/Service.java","other/Service.java")));
    }
}
