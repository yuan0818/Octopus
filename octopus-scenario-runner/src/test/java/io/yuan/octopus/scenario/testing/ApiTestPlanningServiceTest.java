package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class ApiTestPlanningServiceTest {
    static java.util.stream.Stream<ApiTestPlanningService.ReadEvent> sourceReads(ApiTestPlanningService.Result r) {
        return r.reads().stream().filter(e -> !Set.of("LOAD_REQUIREMENTS", "CHECK_REQUIREMENT_COVERAGE", "MODEL_DIAGNOSTIC").contains(e.action()));
    }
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
        assertEquals("DRAFT",result.state());assertEquals(2,sourceReads(result).count());
assertEquals(2,result.sources().size());
        assertEquals(List.of("service"),result.testItems().getFirst().evidenceIds());
        verify(catalog).readFiles(any(),eq(List.of("api/Service.java")));
    }
    @Test void savedBatchSurvivesLaterInvalidJsonAndResumesWithoutRereadingSources() {
        setup();when(catalog.readFiles(any(),anyList())).thenReturn(List.of(evidence("service","api/Service.java",commit)));
        var read=new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("api/Service.java"),"读实现",List.of(),List.of());
        var item=done("service");var batch=new ApiTestPlanningService.Decision("SAVE_ITEMS",List.of(),List.of(),"保存首批",item.testItems(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(read),"fixture"),new FlowModelClient.Response(canonical(batch),"fixture"),new FlowModelClient.Response("{","fixture"));
        var checkpoints=new ArrayList<ApiTestPlanningService.Result>();
        assertThrows(FlowFailure.class,()->service.generate(scope,"/api/analysis/local",null,List.of(),Map.of(),null,checkpoints::add));
        var checkpoint=checkpoints.getLast();assertEquals(1,checkpoint.testItems().size());assertEquals("T01",checkpoint.testItems().getFirst().id());
        assertEquals(3,checkpoint.reads().stream().filter(r->r.action().equals("MODEL_DIAGNOSTIC")).count());
        reset(model);when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(new ApiTestPlanningService.Decision("DONE",List.of(),List.of(),"继续已保存设计",List.of(),List.of())),"fixture"));
        var resumed=service.generate(scope,"/api/analysis/local",null,List.of(),Map.of(),checkpoint,r->{});
        assertEquals(checkpoint.testItems(),resumed.testItems());verify(catalog,times(1)).readFiles(any(),anyList());
    }
    @Test void rejectsCrossVersionEvidenceBeforeCallingModel() {
        setup();var c=new RepositoryCatalogClient.Contract(1,"main",commit,operation.implementations().getFirst().signature(),"POST","/api/analysis/local",Map.of(),Map.of(),Map.of(),List.of());
        when(catalog.sourceContext(any(),anyString(),anyString())).thenReturn(new RepositoryCatalogClient.SourceContext(c,List.of(evidence("entry","api/Api.java","b".repeat(40))),List.of()));
        assertThrows(IllegalArgumentException.class,()->service.generate(scope,"/api/analysis/local",null,List.of()));verify(model,never()).apiTestPlan(any(),anyMap(),any());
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
        assertEquals(List.of("READ_API","SEARCH_FILES","READ_FILES"),sourceReads(result).map(ApiTestPlanningService.ReadEvent::action).toList());
        var original=new RepositoryCatalogClient.SourceEvidence("big",1,commit,"Service.java",1,4000,"REPOSITORY_CODE","x".repeat(210000),false);
        var context=new LinkedHashMap<String,Object>();context.put("contextTokenBudget",60000);context.put("sources",List.of(original));context.put("catalog","a".repeat(40000));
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
        assertEquals("DRAFT",result.state());assertEquals(2,sourceReads(result).count());
        assertTrue(result.reads().stream().anyMatch(r->r.action().equals("MODEL_DIAGNOSTIC")),"恢复必须保留失败诊断");
        verify(catalog,times(1)).readFiles(any(),anyList());
        assertNull(ApiTestPlanningService.resolveFile("../Service.java",List.of("api/Service.java")));
        assertNull(ApiTestPlanningService.resolveFile("Service.java",List.of("api/Service.java","other/Service.java")));
    }
    @Test void naturalLanguageGoalCanExploreImplementationBeforeContract() {
        setup();when(catalog.readFiles(any(),anyList())).thenReturn(List.of(evidence("service","api/Service.java",commit)));
        var files=new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("api/Service.java"),"读取实现",List.of(),List.of());
        var api=new ApiTestPlanningService.Decision("READ_API",List.of(operation.ref()),List.of(),"读取契约",List.of(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(files),"fixture"),
                new FlowModelClient.Response(canonical(api),"fixture"),new FlowModelClient.Response(canonical(files),"fixture"),
                new FlowModelClient.Response(canonical(done("service")),"fixture"));
        var result=service.generate(scope,"本地源码分析到产物一致性验证",null,List.of());
        assertEquals(List.of("READ_FILES","READ_API"),sourceReads(result).map(ApiTestPlanningService.ReadEvent::action).toList());
        var order=inOrder(catalog);order.verify(catalog).readFiles(any(),anyList());order.verify(catalog).sourceContext(any(),anyString(),anyString());
    }
    @Test void browsesSearchesAndReadsUnindexedCrossModuleSourceBeforeApiThenResumesFromEvidence() {
        setup();String path="gateway/src/Policy.kt";
        when(catalog.inventory("repo:1","main",commit,null)).thenReturn(new RepositoryCatalogClient.Inventory("repo:1","app","main",commit,null,
                List.of(new RepositoryCatalogClient.Module(1,"api","api","main",List.of("main")),new RepositoryCatalogClient.Module(2,"gateway","gateway","main",List.of("main"))),List.of("api/Service.java",path),List.of()));
        var options=new io.yuan.octopus.infra.common.SourceExploration.Options(path,null,null,null,null,null,null,null,null,4001,4003);
        var source=new RepositoryCatalogClient.SourceEvidence("filter",2,commit,path,4001,4003,"SOURCE_LINES","class Policy : GlobalFilter",false);
        when(catalog.explore(eq(scope),eq("tree"),any(),eq(io.yuan.octopus.infra.common.SourceExploration.Tree.class))).thenReturn(new io.yuan.octopus.infra.common.SourceExploration.Tree(commit,"",List.of(new io.yuan.octopus.infra.common.SourceExploration.Entry("gateway","DIRECTORY")),2,null,false));
        when(catalog.explore(eq(scope),eq("search"),any(),eq(io.yuan.octopus.infra.common.SourceExploration.Search.class))).thenReturn(new io.yuan.octopus.infra.common.SourceExploration.Search(commit,List.of(new io.yuan.octopus.infra.common.SourceExploration.Match(path,4001,4001,source.text(),false)),1,1,List.of(),null,true));
        when(catalog.explore(eq(scope),eq("file"),any(),eq(RepositoryCatalogClient.FileRead.class))).thenReturn(new RepositoryCatalogClient.FileRead(new io.yuan.octopus.infra.common.SourceExploration.File(commit,path,"OK",4001,4003,4003,null,source.text(),false,List.of()),source));
        var tree=new ApiTestPlanningService.Decision("LIST_TREE",null,null,"浏览",null,null,io.yuan.octopus.infra.common.SourceExploration.Options.root());
        var search=new ApiTestPlanningService.Decision("SEARCH_TEXT",null,null,"搜索",null,null,new io.yuan.octopus.infra.common.SourceExploration.Options("",null,null,40,"GlobalFilter",false,true,"**/*.kt",null,null,null));
        var read=new ApiTestPlanningService.Decision("READ_FILE",null,null,"读实现",null,null,options);
        var api=new ApiTestPlanningService.Decision("READ_API",List.of(operation.ref()),List.of(),"读契约",null,null);
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(tree),"fixture"),new FlowModelClient.Response(canonical(search),"fixture"),new FlowModelClient.Response(canonical(read),"fixture"),new FlowModelClient.Response(canonical(api),"fixture"),new FlowModelClient.Response(canonical(done("filter")),"fixture"));
        var result=service.generate(scope,"生成业务用例",null,List.of());
        assertEquals("DRAFT",result.state());assertEquals(List.of("LIST_TREE","SEARCH_TEXT","READ_FILE","READ_API"),sourceReads(result).map(ApiTestPlanningService.ReadEvent::action).toList());
        assertTrue(result.sources().contains(source));
        reset(model);when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(done("filter")),"fixture"));
        var resumed=service.generate(scope,"生成业务用例",null,List.of(),Map.of(),TestingJson.read(canonical(result),ApiTestPlanningService.Result.class),r->{});
        assertEquals("DRAFT",resumed.state());verify(catalog,times(1)).explore(eq(scope),eq("file"),any(),eq(RepositoryCatalogClient.FileRead.class));
    }
    @Test void exhaustedLegacyFileBudgetCanStillReadMissingContractOnResume() {
        setup();
        var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();
        for(int i=0;i<6;i++)reads.add(new ApiTestPlanningService.ReadEvent("READ_FILES",List.of("api/Service.java"),1));
        var large=new RepositoryCatalogClient.SourceEvidence("service",1,commit,"api/Service.java",1,4000,"REPOSITORY_CODE","x".repeat(125000),true);
        var checkpoint=new ApiTestPlanningService.Result("ANALYZING","取证中",scope,List.of(),List.of(),List.of(large),reads);
        var api=new ApiTestPlanningService.Decision("READ_API",List.of(operation.ref()),List.of(),"补齐契约",List.of(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(api),"fixture"),
                new FlowModelClient.Response(canonical(done("service")),"fixture"));
        var result=service.generate(scope,"本地源码分析到产物一致性验证",null,List.of(),Map.of(),checkpoint,r->{});
        assertEquals("DRAFT",result.state());assertEquals(7,sourceReads(result).count());
        verify(catalog,never()).readFiles(any(),anyList());verify(catalog).sourceContext(any(),anyString(),anyString());
    }
    @Test void reportsMissingContractAndInvalidConclusionSeparately() {
        var d=done("service");
        assertTrue(assertThrows(IllegalArgumentException.class,()->ApiTestPlanningService.validate(d,Set.of("service"),false)).getMessage().contains("READ_API"));
        var blank=new ApiTestPlanningService.Decision("DONE",List.of(),List.of(),"",d.testItems(),d.questions());
        assertEquals("交付结论不能为空",assertThrows(IllegalArgumentException.class,()->ApiTestPlanningService.validate(blank,Set.of("service"),true)).getMessage());
        var longReply=new ApiTestPlanningService.Decision("DONE",List.of(),List.of(),"x".repeat(6001),d.testItems(),d.questions());
        assertEquals("交付结论不能超过 6000 字，请压缩摘要",assertThrows(IllegalArgumentException.class,()->ApiTestPlanningService.validate(longReply,Set.of("service"),true)).getMessage());
    }
    @Test void exhaustedPreviewBudgetStillAllowsTargetedMethodEvidence() {
        setup();
        var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();
        for(int i=0;i<6;i++)reads.add(new ApiTestPlanningService.ReadEvent("READ_FILES",List.of("api/Service.java"),1));
        var checkpoint=new ApiTestPlanningService.Result("ANALYZING","取证中",scope,List.of(),List.of(),List.of(evidence("preview","api/Service.java",commit)),reads);
        var method=new RepositoryCatalogClient.SourceEvidence("finish",1,commit,"api/Service.java",400,420,"METHOD_CODE","void finish(){ task.setStatus(\"COMPLETED\"); }",false);
        when(catalog.readMethods(scope,List.of("api/Service.java#finish"))).thenReturn(List.of(method));
        var request=new ApiTestPlanningService.Decision("READ_METHODS",List.of(),List.of("api/Service.java#finish"),"补齐终态",List.of(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(request),"fixture"),
                new FlowModelClient.Response(canonical(done("finish")),"fixture"));
        var result=service.generate(scope,"/api/analysis/local",null,List.of(),Map.of(),checkpoint,r->{});
        assertEquals("DRAFT",result.state());assertEquals("READ_METHODS",sourceReads(result).toList().getLast().action());
        verify(catalog,never()).readFiles(any(),anyList());assertEquals(List.of("finish"),result.testItems().getFirst().evidenceIds());
    }
    @Test void rereadingEvictedMethodRestoresEvidenceWithoutDuplicatingCheckpoint() {
        setup();
        var method=new RepositoryCatalogClient.SourceEvidence("method",1,commit,"api/Service.java",40,50,"METHOD_CODE","void finish(){ task.setStatus(\"COMPLETED\"); }",false);
        var checkpoint=new ApiTestPlanningService.Result("ANALYZING","取证中",scope,List.of(),List.of(),List.of(method),
                List.of(new ApiTestPlanningService.ReadEvent("READ_METHODS",List.of("api/Service.java#finish"),1)));
        when(catalog.readMethods(scope,List.of("api/Service.java#finish"))).thenReturn(List.of(method));
        var request=new ApiTestPlanningService.Decision("READ_METHODS",List.of(),List.of("api/Service.java#finish"),"补读被压缩的正文",List.of(),List.of());
        when(model.apiTestPlan(any(),anyMap(),any())).thenReturn(new FlowModelClient.Response(canonical(request),"fixture"),
                new FlowModelClient.Response(canonical(done("method")),"fixture"));
        var result=service.generate(scope,"/api/analysis/local",null,List.of(),Map.of(),checkpoint,r->{});
        assertEquals("DRAFT",result.state());
        assertEquals(1,result.sources().stream().filter(s->s.id().equals("method")).count());
        assertEquals("method",result.sources().getLast().id());
        assertEquals(2,result.reads().stream().filter(r->r.action().equals("READ_METHODS")).count());
    }
    @Test void contextCompactionPreservesFocusedMethodIncludingItsTerminalTransition() {
        var preview=new RepositoryCatalogClient.SourceEvidence("preview",1,commit,"api/Large.java",1,4000,"REPOSITORY_CODE","x".repeat(150000),true);
        var method=new RepositoryCatalogClient.SourceEvidence("terminal",1,commit,"api/Large.java",600,900,"METHOD_CODE","work();\n".repeat(2000)+"task.setStatus(\"COMPLETED\");",false);
        var context=new LinkedHashMap<String,Object>();context.put("contextTokenBudget",60000);context.put("sources",List.of(preview,method));context.put("other","x".repeat(70000));
        ApiTestPlanningService.fitContext(context);
        var compact=(List<RepositoryCatalogClient.SourceEvidence>)context.get("sources");
        assertEquals(method,compact.stream().filter(s->s.id().equals("terminal")).findFirst().orElseThrow());
        assertTrue(compact.stream().filter(s->s.id().equals("preview")).allMatch(s->s.text().length()<preview.text().length()));
        assertTrue(canonical(context).length()<200000);assertTrue(compact.stream().anyMatch(s->s.text().endsWith("task.setStatus(\"COMPLETED\");")));
    }
    @Test void longChainContractsLeaveImplementationBudgetAndRestoreOnRetry() {
        setup();
        var operations=new ArrayList<TestingModel.Operation>();
        for(int i=0;i<12;i++)operations.add(CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,"main",commit,
                "app.Api.step"+i+"():app.Task","GET","/api/steps/"+i),"app","api"));
        when(repositories.resolve(any(),anyString(),anySet())).thenReturn(new RepositoryPlanningContext.Resolved(operations,Map.of(),null));
        when(catalog.sourceContext(any(),anyString(),anyString())).thenAnswer(i->{
            String path=i.getArgument(2);var op=operations.stream().filter(o->o.path().equals(path)).findFirst().orElseThrow();
            var contract=new RepositoryCatalogClient.Contract(1,"main",commit,op.implementations().getFirst().signature(),"GET",path,Map.of(),Map.of(),Map.of(),List.of());
            return new RepositoryCatalogClient.SourceContext(contract,List.of(evidence(path,"api/Api.java",commit)),List.of());
        });
        when(catalog.readFiles(any(),anyList())).thenReturn(List.of(evidence("service","api/Service.java",commit)));
        when(model.apiTestPlan(any(),anyMap(),any())).thenAnswer(i->{
            Map<String,Object> context=i.getArgument(1);
            assertEquals(12,((Map<?,?>)context.get("contracts")).size());
            var sources=(List<RepositoryCatalogClient.SourceEvidence>)context.get("sources");
            var decision=sources.stream().anyMatch(s->s.id().equals("service"))?done("service"):
                    new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("api/Service.java"),"读取实现",List.of(),List.of());
            return new FlowModelClient.Response(canonical(decision),"fixture");
        });
        var goal=String.join("、",operations.stream().map(TestingModel.Operation::path).toList());
        var result=service.generate(scope,goal,null,List.of());assertEquals("DRAFT",result.state());
        var resumed=service.generate(scope,"验证完整链路",null,List.of(),Map.of(),result,r->{});
        assertEquals("DRAFT",resumed.state());assertEquals(13,sourceReads(resumed).count());
        verify(catalog,times(24)).sourceContext(any(),anyString(),anyString());verify(catalog,times(1)).readFiles(any(),anyList());
    }
}
