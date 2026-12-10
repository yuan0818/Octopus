package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatastoreDesignTest {
    static Operation operation() {
        return new Operation("orders.pay","v1","shop","orders","POST","/pay",Map.of(),Map.of(),
                Map.of("200",Map.of("type","object","properties",Map.of("success",Map.of("type","boolean"),"orderId",Map.of("type","string")))),
                List.of(),new Source("MANUAL","fixture","fixture"),List.of("http","json"),null);
    }
    static VerificationPlan plan(String kind,String key) {
        var original=DatastoreChecksTest.check(kind,key);
        return new VerificationPlan(kind,new VerificationPlan.Source("repo","module",kind.toLowerCase()),original.description(),original.sql(),original.redis(),null,original.expect(),1000);
    }
    static DatastoreDesign.Context context() {
        return new DatastoreDesign.Context(Map.of(plan("SQL","order.id").connection(),"SQL",plan("REDIS","order.id").connection(),"REDIS"),Map.of("tenant.id",new Variable("integer",false)));
    }
    static ApiTestPlanningService.Item item(List<VerificationPlan> plans) {
        var checks=new ArrayList<CaseDesign.Check>();checks.add(new CaseDesign.Check("success","JSON_EQUALS","$.success","true"));
        for(int i=0;i<plans.size();i++)checks.add(new CaseDesign.Check("store"+i,DatastoreChecks.KIND,null,canonical(plans.get(i))));
        return new ApiTestPlanningService.Item("paid","支付后写入订单与缓存","NORMAL",List.of(),List.of("支付"),List.of("订单和缓存为 PAID"),List.of("S1"),"API",List.of(),
                new CaseDesign(List.of(new CaseDesign.Call("pay",operation().ref(),List.of(),List.of(new Output("order.id","$.orderId","string",false)),200,checks,List.of("S1")))));
    }
    static Flow flow(List<VerificationPlan> plans) {
        var item=item(plans);CaseDesign.validate(item.execution(),Set.of(operation().ref()),Set.of("S1"));
        return DesignedCaseCompiler.materialize(item,Map.of(operation().ref(),operation()),"scope",context());
    }
    static TestIR compile(Flow flow) {
        var store=mock(BusinessKnowledgeStore.class);when(store.operation(operation().ref())).thenReturn(operation());
        when(store.flow(flow.flowId(),flow.revision())).thenReturn(new FlowRevision(flow,hash(flow),"CONFIRMED","fixture","now"));
        return new ScenarioPlanner(store,new IrValidator(new CapabilityRegistry())).generate(flow.flowId(),flow.revision(),flow.testPoints().getFirst().id(),List.of());
    }
    @Test void generatedSqlAndRedisSurviveDesignCompilationAndRuntimeOrdering() {
        var plans=List.of(plan("SQL","order.id"),plan("REDIS","order.id"));
        var flow=read(canonical(flow(plans)),Flow.class);CaseDesign.validateTrace(flow);
        assertFalse(flow.initialContext().containsKey("order.id"));
        var ir=compile(flow);assertTrue(ir.requiresCapabilities().containsAll(List.of("verify.sql","verify.redis")));
        assertEquals(2,DatastoreChecks.of(ir.steps().getFirst()).size());
        for(int i=0;i<plans.size();i++)assertEquals(canonical(plans.get(i)),canonical(DatastoreChecks.plan(DatastoreChecks.of(ir.steps().getFirst()).get(i))));
        var registry=new CapabilityRegistry();
        var compiled=new JmxCompiler(new IrValidator(registry),registry).compile(ir,new ExecutionProfile(Map.of("shop.orders",new Target("http://127.0.0.1:1")),Map.of(),Map.of(),"test"));
        assertTrue(compiled.jmx().indexOf("step:pay")<compiled.jmx().indexOf("verify:pay:store0"));
        assertTrue(flow.testPoints().getFirst().generatedFrom().expectationSources().containsKey("pay/store1"));
        assertNativePlanningAndCompilation(plans);
    }
    private void assertNativePlanningAndCompilation(List<VerificationPlan> plans) {
        var version="a".repeat(40);
        var scope=new RepositoryPlanningContext.Scope("repo",List.of("module"),"main",version);
        var op=CodeOperationFactory.withContract(CodeOperationFactory.create(
                new RepositoryCatalogClient.Endpoint(1,"main",version,"Orders.pay():Order","POST","/pay"),"shop","orders"),
                Map.of(),Map.of(),operation().responseSchema());
        var source=new RepositoryCatalogClient.SourceEvidence("S1",1,version,"module/Orders.java",1,3,"SOURCE_LINES",
                "void pay(String id) { orders.update(id, \"PAID\"); cache.set(id, \"PAID\"); }",false);
        var entry=new RepositoryCatalogClient.SourceEvidence("entry",1,version,"module/Api.java",1,3,"SOURCE_LINES","void pay(String id) { service.pay(id); }",false);
        var original=item(plans);var call=original.execution().calls().getFirst();
        var item=new ApiTestPlanningService.Item(original.id(),original.title(),original.category(),original.preconditions(),original.steps(),original.expected(),original.evidenceIds(),original.automation(),original.missing(),
                new CaseDesign(List.of(new CaseDesign.Call(call.id(),op.ref(),call.inputs(),call.outputs(),call.expectedStatus(),call.checks(),call.evidenceIds()))));
        var repositories=mock(RepositoryPlanningContext.class);var catalog=mock(RepositoryCatalogClient.class);var model=mock(FlowModelClient.class);
        when(repositories.resolve(any(),anyString(),anySet())).thenReturn(new RepositoryPlanningContext.Resolved(List.of(op),Map.of(),null));
        when(catalog.inventory("repo","main",version,null)).thenReturn(new RepositoryCatalogClient.Inventory("repo","shop","main",version,null,
                List.of(new RepositoryCatalogClient.Module(1,"module","module","main",List.of("main"))),List.of(entry.filePath(),source.filePath()),List.of()));
        when(catalog.sourceContext(any(),eq("POST"),eq("/pay"))).thenReturn(new RepositoryCatalogClient.SourceContext(
                new RepositoryCatalogClient.Contract(1,"main",version,"Orders.pay():Order","POST","/pay",Map.of(),Map.of(),op.responseSchema(),List.of()),List.of(entry),List.of()));
        when(catalog.readFiles(any(),eq(List.of(source.filePath())))).thenReturn(List.of(source));
        Map<String,Object> background=Map.of("modulePath","module","connections",List.of(
                Map.of("id","sql","kind","mysql","notes","orders(id,status)"),Map.of("id","redis","kind","redis","notes","order:{id} JSON status")),"variables",List.of());
        var taskContext=Map.<String,Object>of("environment","fixture","structuredCaseDesign",true,"configuredContexts",List.of(background));
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        when(model.apiTestPlan(any(),anyMap(),any())).thenAnswer(invocation->{
            assertEquals(taskContext,((Map<?,?>)invocation.getArgument(1)).get("taskContext"));
            int round=requests.getAndIncrement();
            if(round==1)return new FlowModelClient.Response(canonical(new ApiTestPlanningService.Decision("READ_DATASTORE_SCHEMA",List.of(),List.of(),"读取实际 DDL",List.of(),List.of(),null,List.of(),List.of(new DatastoreSchemaService.Request("module","sql",List.of("orders"))))),"fixture");
            if(round==0)return new FlowModelClient.Response(canonical(new ApiTestPlanningService.Decision("READ_FILES",List.of(),List.of(source.filePath()),"读取支付实现",List.of(),List.of())),"fixture");
            if(round==2)return new FlowModelClient.Response(canonical(StorageVerificationTest.assess(StorageVerificationTest.review(op.ref(),plans.stream().map(p->StorageVerificationTest.dependency(p.kind().toLowerCase(),p.kind(),p.sql()!=null?p.sql().table():p.redis().keyPrefix(),"STATE",List.of())).toList()))),"fixture");
            var reviewed=StorageVerificationTest.withChecks(item,List.of(StorageVerificationTest.obligation("pay","sql","store0"),StorageVerificationTest.obligation("pay","redis","store1")));
            return new FlowModelClient.Response(canonical(new ApiTestPlanningService.Decision("DONE",List.of(),List.of(),"已设计数据库和缓存检查，尚未执行",List.of(reviewed),List.of())),"fixture");
        });
        var service=new ApiTestPlanningService(repositories,catalog,model);
        var schemas=mock(DatastoreSchemaService.class);
        when(schemas.read(any(),eq("fixture"),eq(List.of("orders")))).thenAnswer(i->DatastoreSchemaServiceTest.fixture(i.getArgument(0),"fixture"));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"datastoreSchemas",schemas);
        var design=service.generate(scope,"/pay 验证数据库和缓存状态","fixture",List.of(),taskContext,null,r->{});
        assertEquals("DRAFT",design.state());assertEquals(List.of(entry,source),design.sources());
        assertFalse(design.reads().stream().anyMatch(r->"CHECK_RESPONSE_COVERAGE".equals(r.action())),"独立状态检查不能被标成完整响应覆盖");
        var contexts=mock(ProjectContextService.class);var knowledge=mock(BusinessKnowledgeStore.class);
        when(contexts.modelContext("repo","","fixture")).thenReturn(Map.of("modulePath",""));
        when(contexts.modelContext("repo","module","fixture")).thenReturn(background);
        when(knowledge.saveOperation(any())).thenAnswer(i->i.getArgument(0));
        var compiler=new DesignedCaseCompiler(repositories,knowledge);
        org.springframework.test.util.ReflectionTestUtils.setField(compiler,"projectContexts",contexts);
        var candidate=compiler.compile(design,"fixture","fixture").getFirst();
        assertEquals(2,candidate.flow().testPoints().getFirst().assertions().get("pay").stream().filter(a->DatastoreChecks.KIND.equals(a.kind())).count());
        assertThrows(IllegalArgumentException.class,()->compiler.compile(design,"fixture"));
        verify(contexts,never()).runtimeConnection(any(),any(),any());
    }
    @Test void inventedConnectionFutureVariableAndSensitiveOutputAreRejected() {
        var plan=plan("SQL","future.id");assertThrows(IllegalArgumentException.class,()->flow(List.of(plan)));
        var valid=plan("SQL","order.id");
        var foreign=new VerificationPlan("SQL",new VerificationPlan.Source("foreign","module","sql"),valid.description(),valid.sql(),null,null,valid.expect(),1000);
        assertThrows(IllegalArgumentException.class,()->flow(List.of(foreign)));
        var item=item(List.of(valid));var call=item.execution().calls().getFirst();
        var secret=new CaseDesign.Call(call.id(),call.operationRef(),call.inputs(),List.of(new Output("order.id","$.orderId","string",true)),call.expectedStatus(),call.checks(),call.evidenceIds());
        var bad=new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),new CaseDesign(List.of(secret)));
        assertThrows(IllegalArgumentException.class,()->DesignedCaseCompiler.materialize(bad,Map.of(operation().ref(),operation()),"scope",context()));
    }
    @Test void configuredQueryOnlyVariableIsDeclaredButNotInvented() {
        var original=plan("SQL","order.id");
        var filters=new ArrayList<>(original.sql().where());filters.add(new VerificationPlan.Filter("tenant_id","EQ",new VerificationPlan.Value("context","tenant.id")));
        var plan=new VerificationPlan("SQL",original.connection(),original.description(),new VerificationPlan.Sql("orders",List.of("status"),false,filters),null,null,original.expect(),1000);
        var flow=flow(List.of(plan));assertEquals("integer",flow.initialContext().get("tenant.id").type());
        assertDoesNotThrow(()->compile(flow));
    }
    @Test void laterFillingCannotDropOrRewriteGeneratedDatastoreOracle() {
        var flow=flow(List.of(plan("SQL","order.id")));var point=flow.testPoints().getFirst();
        var changed=new LinkedHashMap<>(point.assertions());changed.put("pay",changed.get("pay").stream().filter(a->!DatastoreChecks.KIND.equals(a.kind())).toList());
        var bad=new TestPoint(point.id(),point.title(),point.covers(),changed,point.inputOverrides(),null,null,null,point.generatedFrom());
        assertThrows(IllegalArgumentException.class,()->CaseDesign.validateTrace(flow.withCalls(flow.nodes(),List.of(bad))));
    }
}
