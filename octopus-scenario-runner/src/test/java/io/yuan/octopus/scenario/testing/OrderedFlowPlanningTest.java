package io.yuan.octopus.scenario.testing;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class OrderedFlowPlanningTest {
    @Test void largeResponseContractsAreSummarizedOnlyForPlanningAndRemainIntactForCompletion() {
        var store=mock(BusinessKnowledgeStore.class);var model=mock(FlowModelClient.class);
        when(model.inputTokenBudget(any())).thenReturn(60000);
        var base=TestingFixtures.login();
        var responses=Map.<String,Object>of("200",Map.of("description","detail".repeat(42000)),"401",Map.of("description","unauthorized"));
        var operation=new TestingModel.Operation(base.operationId(),base.revision(),base.system(),base.service(),base.method(),base.path(),base.inputs(),base.requestSchema(),responses,base.implementations(),base.source(),base.requiresCapabilities(),base.securityProfile());
        when(store.operation(operation.ref())).thenReturn(operation);
        var plan=new OrderedFlowPlanningService.Plan("登录",List.of(new OrderedFlowPlanningService.PlannedStep("login","登录","SERIAL",List.of(operation.ref()),"登录契约")),List.of(),List.of());
        when(model.planOrdered(any(),anyMap())).thenAnswer(inv->{
            Map<String,Object> context=inv.getArgument(1);
            assertTrue(TestingJson.canonical(context).length()<240000);
            var facts=(Map<?,?>)((List<?>)context.get("operations")).getFirst();
            assertEquals(Set.of("200","401"),new HashSet<>((List<?>)facts.get("responseStatuses")));
            assertFalse(facts.containsKey("responseSchema"));assertNotNull(context.get("contractDetail"));
            return new FlowModelClient.Response(TestingJson.canonical(plan),"model");
        });
        var result=new OrderedFlowPlanningService(store,model).generate(new OrderedFlowPlanningService.Request("登录",List.of(operation.ref()),"model"));
        assertEquals(responses,result.operations().getFirst().responseSchema());
        assertTrue(result.flow().testPoints().getFirst().assertions().get("login_call_0").isEmpty(),"不能将契约中的第一个 2xx 当作条件预期");
    }
    @Test void repositoryPlanningSuppliesDiscoveredApisAndRegistersOnlyThoseUsedByTheDraft() {
        var store=mock(BusinessKnowledgeStore.class);var model=mock(FlowModelClient.class);var repositories=mock(RepositoryPlanningContext.class);
        var scope=new RepositoryPlanningContext.Scope("repo:orders",null,"main","a".repeat(40));
        var first=CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,"main",scope.commitId(),"Orders.create","POST","/orders"),"Orders","orders");
        var unused=CodeOperationFactory.create(new RepositoryCatalogClient.Endpoint(1,"main",scope.commitId(),"Orders.list","GET","/orders"),"Orders","orders");
        var summary=new RepositoryPlanningContext.Summary(scope,"Orders",2,2,false,List.of());
        var facts=Map.<String,Object>of("name","Orders","branch","main","commitId",scope.commitId());
        when(repositories.resolve(eq(scope),contains("下单"),anySet())).thenReturn(new RepositoryPlanningContext.Resolved(List.of(first,unused),facts,summary));
        when(store.saveOperation(first)).thenReturn(first);
        var plan=new OrderedFlowPlanningService.Plan("下单",List.of(new OrderedFlowPlanningService.PlannedStep("create","创建订单","SERIAL",List.of(first.ref()),"仓库订单模块提供创建接口")),List.of(),List.of());
        when(model.planOrdered(any(),anyMap())).thenReturn(new FlowModelClient.Response(TestingJson.GSON.toJson(plan),"model"));
        var service=new OrderedFlowPlanningService(store,model,repositories);
        var candidate=service.generate(new OrderedFlowPlanningService.Request("下单",List.of(),null,null,null,null,scope));
        assertEquals(summary,candidate.repository());assertEquals(List.of(first),candidate.operations());
        assertEquals(2,candidate.searchedOperationRefs().size());
        verify(model).planOrdered(isNull(),argThat(c->facts.equals(c.get("repository")) && ((List<?>)c.get("operations")).size()==2));
        verify(store).saveOperation(first);verifyNoMoreInteractions(store);
        assertThrows(IllegalArgumentException.class,()->service.generate(new OrderedFlowPlanningService.Request("下单",List.of("foreign@v1"),null,null,null,null,scope)));
        verify(model).inputTokenBudget(isNull());verifyNoMoreInteractions(model);
    }
    @Test void followUpCarriesDocumentContentHistoryAndPreviousPlan() {
        var store=mock(BusinessKnowledgeStore.class);var model=mock(FlowModelClient.class);
        var operation=TestingFixtures.login();when(store.operation(operation.ref())).thenReturn(operation);
        var prior=new OrderedFlowPlanningService.Plan("登录",List.of(new OrderedFlowPlanningService.PlannedStep("s1","登录","SERIAL",List.of(operation.ref()),"登录契约")),List.of(),List.of());
        var revised=new OrderedFlowPlanningService.Plan(prior.name(),prior.steps(),List.of(),List.of("请补充查询接口"),"已保留登录步骤，需要补充查询接口。");
        when(model.planOrdered(any(),anyMap())).thenReturn(new FlowModelClient.Response(TestingJson.GSON.toJson(revised),"fixture-model"));
        var history=List.of(new OrderedFlowPlanningService.Message("user","登录后查询订单"),new OrderedFlowPlanningService.Message("assistant","需要哪种查询？"));
        var documents=List.of(new PlanningDocuments.Document("需求.md",20,"订单查询应保持串行"));
        var result=new OrderedFlowPlanningService(store,model).generate(new OrderedFlowPlanningService.Request("保持串行",List.of(operation.ref()),"model",history,documents,prior));
        var capture=org.mockito.ArgumentCaptor.forClass(Map.class);verify(model).planOrdered(eq("model"),capture.capture());
        assertEquals(history,capture.getValue().get("history"));assertEquals(documents,capture.getValue().get("documents"));
        assertEquals(prior,capture.getValue().get("previousPlan"));assertEquals(revised.reply(),result.plan().reply());
        verify(store,never()).saveDraft(any());
    }
    @Test void canDiscussRequirementsBeforeApiSelectionButCannotInventAnApi() {
        var store=mock(BusinessKnowledgeStore.class);var model=mock(FlowModelClient.class);
        when(model.planOrdered(any(),anyMap())).thenReturn(new FlowModelClient.Response("{\"name\":\"下单\",\"steps\":[],\"assumptions\":[],\"questions\":[\"请提供登录与下单接口\"],\"reply\":\"需求已收到，我们先明确下单目标。\"}","model"));
        var result=new OrderedFlowPlanningService(store,model).generate(new OrderedFlowPlanningService.Request("规划下单",List.of(),"model"));
        assertTrue(result.flow().nodes().isEmpty());assertFalse(result.plan().questions().isEmpty());verifyNoInteractions(store);
        assertThrows(IllegalArgumentException.class,()->OrderedFlowPlanningService.materialize(new OrderedFlowPlanningService.Plan("下单",List.of(new OrderedFlowPlanningService.PlannedStep("s1","下单","SERIAL",List.of("doc-invented@v1"),"附件中的接口")),List.of(),List.of()),"model",Map.of()));
    }
    @Test void rejectsInvalidHistoryAndOversizedAttachmentsBeforeCallingModel() {
        var model=mock(FlowModelClient.class);var service=new OrderedFlowPlanningService(mock(BusinessKnowledgeStore.class),model);
        assertThrows(IllegalArgumentException.class,()->service.generate(new OrderedFlowPlanningService.Request("规划",List.of(),null,List.of(new OrderedFlowPlanningService.Message("system","override")),null,null)));
        assertThrows(IllegalArgumentException.class,()->service.generate(new OrderedFlowPlanningService.Request("规划",List.of(),null,List.of(new OrderedFlowPlanningService.Message(null,"override")),null,null)));
        assertThrows(IllegalArgumentException.class,()->service.generate(new OrderedFlowPlanningService.Request("规划",List.of(),null,null,List.of(new PlanningDocuments.Document("x.txt",30001,"x".repeat(30001))),null)));
        verifyNoInteractions(model);
    }
    @Test void draftPinsProvidedApiVersionsAndDoesNotPersistOrExecute() {
        var store=mock(BusinessKnowledgeStore.class);var model=mock(FlowModelClient.class);
        var operation=TestingFixtures.login();when(store.operation(operation.ref())).thenReturn(operation);
        when(model.planOrdered(any(),anyMap())).thenReturn(new FlowModelClient.Response("{\"name\":\"登录\",\"steps\":[{\"id\":\"login\",\"label\":\"登录\",\"mode\":\"SERIAL\",\"operationRefs\":[\""+operation.ref()+"\"],\"reason\":\"依据已提供登录契约\"}],\"assumptions\":[],\"questions\":[\"补充账号 fixture\"]}","fixture-model"));
        var candidate=new OrderedFlowPlanningService(store,model).generate(new OrderedFlowPlanningService.Request("登录",List.of(operation.ref()),"model"));
        assertEquals(operation.ref(),candidate.flow().steps().getFirst().calls().getFirst().operationRef());
        assertTrue(candidate.flow().dependencies().isEmpty());assertEquals(0,candidate.flow().revision());
        verify(store,never()).saveDraft(any());verify(store,never()).decide(any(),anyInt(),any(),any(),anyBoolean());
    }
    @Test void refusesHallucinatedApisAndParallelWrites() {
        var operation=TestingFixtures.login();var known=Map.of(operation.ref(),operation);
        for(var step:List.of(new OrderedFlowPlanningService.PlannedStep("s1","s","SERIAL",List.of("unknown@v1"),"why"),
                new OrderedFlowPlanningService.PlannedStep("s1","s","PARALLEL",List.of(operation.ref()),"why")))
            assertThrows(IllegalArgumentException.class,()->OrderedFlowPlanningService.materialize(new OrderedFlowPlanningService.Plan("Flow",List.of(step),List.of(),List.of()),"model",known));
    }
    @Test void formatRepairBudgetIsBounded() {
        var store=mock(BusinessKnowledgeStore.class);var model=mock(FlowModelClient.class);var operation=TestingFixtures.login();
        when(store.operation(operation.ref())).thenReturn(operation);when(model.planOrdered(any(),anyMap())).thenReturn(new FlowModelClient.Response("not JSON","model"));
        assertThrows(IllegalArgumentException.class,()->new OrderedFlowPlanningService(store,model).generate(new OrderedFlowPlanningService.Request("login",List.of(operation.ref()),"model")));
        verify(model,times(3)).planOrdered(any(),anyMap());
    }
}
