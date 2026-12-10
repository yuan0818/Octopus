package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.scenario.extension.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VerificationToolPlanningTest {
    @Test void agentDiscoversPreparesAndCompilesOnlyAfterEnvironmentDdlWithoutExecutingBusinessQueries() {
        var fixture=new FullResponseCompilationTest();String commit="a".repeat(40);var base=fixture.operation();
        var operation=new TestingModel.Operation(base.operationId(),base.revision(),base.system(),base.service(),base.method(),base.path(),base.inputs(),base.requestSchema(),base.responseSchema(),
                List.of(new TestingModel.Implementation(1,"main",commit,"Orders.get()")),base.source(),base.requiresCapabilities(),base.securityProfile());
        var scope=new RepositoryPlanningContext.Scope("repo",List.of("module"),"main",commit);
        var repositories=mock(RepositoryPlanningContext.class);var catalog=mock(RepositoryCatalogClient.class);var models=mock(FlowModelClient.class);
        when(repositories.resolve(any(),anyString(),anySet())).thenReturn(new RepositoryPlanningContext.Resolved(List.of(operation),Map.of(),null));
        when(catalog.inventory("repo","main",commit,null)).thenReturn(new RepositoryCatalogClient.Inventory("repo","shop","main",commit,null,
                List.of(new RepositoryCatalogClient.Module(1,"shop","module","main",List.of("main"))),List.of("module/Orders.java"),List.of()));
        var evidence=new RepositoryCatalogClient.SourceEvidence("S1",1,commit,"module/Orders.java",1,10,"METHOD_CODE","record Order(long id,String status) {}",false);
        when(catalog.sourceContext(any(),anyString(),anyString())).thenReturn(new RepositoryCatalogClient.SourceContext(
                new RepositoryCatalogClient.Contract(1,"main",commit,"Orders.get()","GET","/orders/{id}",Map.of(),Map.of(),operation.responseSchema(),List.of()),List.of(evidence),List.of()));
        when(catalog.readFiles(any(),anyList())).thenReturn(List.of(evidence));
        var schemas=mock(DatastoreSchemaService.class);
        when(schemas.read(any(),eq("fixture"),anyList())).thenAnswer(i->DatastoreSchemaServiceTest.fixture(i.getArgument(0),"fixture"));
        var functions=new FunctionCatalogService(mock(ExtensionService.class),"unused","");
        var service=new ApiTestPlanningService(repositories,catalog,models);
        ReflectionTestUtils.setField(service,"datastoreSchemas",schemas);ReflectionTestUtils.setField(service,"functionCatalog",functions);
        var prepare=new ApiTestPlanningService.FunctionCall("prepare_verification",canonical(Map.of("name","verify.response@1","arguments",Map.of("plan",CaseDesign.value(fixture.plan())))));
        var round=new AtomicInteger();
        when(models.apiTestPlan(any(),anyMap(),any())).thenAnswer(i->{
            Map<String,Object> context=i.getArgument(1);assertTrue(canonical(context.get("functionTools")).contains("prepare_verification"));
            int n=round.getAndIncrement();ApiTestPlanningService.Decision decision;
            if(n==0)decision=new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of("module/Orders.java"),"读实现",List.of(),List.of());
            else if(n==1)decision=tools(List.of(prepare));
            else if(n==2) {
                assertTrue(canonical(context.get("toolResult")).contains("error"),"SQL tool must not prepare without live schema evidence");
                decision=new ApiTestPlanningService.Decision("READ_DATASTORE_SCHEMA",List.of(),List.of(),"读取 DDL",List.of(),List.of(),null,List.of(),List.of(new DatastoreSchemaService.Request("module","sql",List.of("orders"))));
            } else if(n==3)decision=tools(List.of(new ApiTestPlanningService.FunctionCall("search_functions","{\"query\":\"完整响应\",\"stage\":\"RESPONSE_VERIFY\"}"),
                    new ApiTestPlanningService.FunctionCall("describe_function","{\"name\":\"verify.response@1\"}"),prepare));
            else if(n==4)decision=StorageVerificationTest.assess(StorageVerificationTest.review(operation.ref(),List.of(StorageVerificationTest.dependency("db","SQL","orders","RESPONSE",List.of("$.id","$.status")))));
            else {
                var records=(List<?>)context.get("functionResults");var result=(Map<?,?>)((Map<?,?>)records.getLast()).get("result");
                assertEquals("NOT_EXECUTED",result.get("state"));var check=(Map<?,?>)result.get("check");
                var draft=fixture.item((String)check.get("expectedJson"));
                var item=new ApiTestPlanningService.Item(draft.id(),draft.title(),draft.category(),List.of("存在本次请求对应订单"),List.of("查询订单详情"),List.of("接口完整内容与数据库一致"),draft.evidenceIds(),draft.automation(),draft.missing(),draft.execution());
                decision=new ApiTestPlanningService.Decision("DONE",List.of(),List.of(),"完整响应校验已配置，尚未运行",List.of(StorageVerificationTest.withChecks(item,List.of(StorageVerificationTest.obligation("get","db","full")))),List.of());
            }
            return new FlowModelClient.Response(canonical(decision),"fixture");
        });
        var task=Map.<String,Object>of("environment","fixture","configuredContexts",List.of(Map.of("modulePath","module","connections",List.of(Map.of("id","sql","kind","mysql")),"variables",List.of())));
        var design=service.generate(scope,"/orders/{id} 完整响应与数据库一致",null,List.of(),task);
        assertEquals("DRAFT",design.state());assertEquals(4,design.reads().stream().filter(r->r.action().equals("FUNCTION_TOOL")).count());
        var item=design.testItems().getFirst();var flow=DesignedCaseCompiler.materialize(item,Map.of(operation.ref(),operation),"scope",DatastoreDesignTest.context());
        var knowledge=mock(BusinessKnowledgeStore.class);when(knowledge.operation(operation.ref())).thenReturn(operation);
        when(knowledge.flow(flow.flowId(),flow.revision())).thenReturn(new TestingModel.FlowRevision(flow,hash(flow),"CONFIRMED","fixture","now"));
        var registry=new CapabilityRegistry();var validator=new IrValidator(registry);
        var ir=new ScenarioPlanner(knowledge,validator).generate(flow.flowId(),flow.revision(),flow.testPoints().getFirst().id(),List.of());
        var compiled=new JmxCompiler(validator,registry).compile(ir,new TestingModel.ExecutionProfile(Map.of("shop.orders",new TestingModel.Target("http://127.0.0.1:1")),Map.of("id",1),Map.of(),"fixture"));
        assertTrue(compiled.jmx().contains("ResponseVerificationRuntime"));assertTrue(compiled.jmx().contains("oct.httpResponse"));
        assertEquals(1,ir.steps().getFirst().assertions().stream().filter(a->a.kind().equals(DatastoreChecks.RESPONSE)).count());
        var resumed=service.generate(scope,"/orders/{id} 完整响应与数据库一致",null,List.of(),task,design,r->{});
        assertEquals("DRAFT",resumed.state());
        assertEquals(4,resumed.reads().stream().filter(r->r.action().equals("FUNCTION_TOOL")).count(),"Resume must reuse tool results without extra calls");
        assertEquals(design.testItems(),resumed.testItems());
        verify(schemas,times(1)).read(any(),eq("fixture"),anyList());
    }
    private static ApiTestPlanningService.Decision tools(List<ApiTestPlanningService.FunctionCall> calls) {
        return new ApiTestPlanningService.Decision("FUNCTION_TOOLS",List.of(),List.of(),"配置校验工具",List.of(),List.of(),null,List.of(),List.of(),calls);
    }
}
