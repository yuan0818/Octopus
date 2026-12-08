package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AgentRegressionWorkflowTest {
    final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    final BusinessTestImpactBridge impact=mock(BusinessTestImpactBridge.class);
    final RegressionBatchService batches=mock(RegressionBatchService.class);
    final AgentRegressionWorkflow workflow=new AgentRegressionWorkflow(catalog,impact,batches);
    final Context context=new Context(new RepositoryPlanningContext.Scope("orders",List.of("api"),"main","b".repeat(40)),null,null,null,null,"test",null,null,"a".repeat(40));
    final Session session=new Session();final Turn turn=new Turn();final Task task=new Task();
    AgentRegressionWorkflowTest() {
        session.id="session";turn.context=context;task.id="stable-task";
        when(catalog.scope("orders")).thenReturn(new RepositoryCatalogClient.Scope("orders","Orders","/orders",List.of(
            new RepositoryCatalogClient.Module(1,"api","api","main",List.of("main")),
            new RepositoryCatalogClient.Module(2,"web","web","main",List.of("main")))));
        when(catalog.versions("orders","main")).thenReturn(List.of(
            new RepositoryCatalogClient.Version("a".repeat(40),List.of(1L,2L),List.of()),
            new RepositoryCatalogClient.Version("b".repeat(40),List.of(1L,2L),List.of())));
    }
    @Test void scopesResolveToRealModuleIdsAndStableBatchIdempotency() {
        var request=workflow.prepare(session,turn,task);
        assertEquals(List.of(1L),request.projectIds());assertEquals("agent:stable-task",request.idempotencyKey());
        assertEquals(context.baseCommitId(),request.baseCommitId());assertNull(request.callbackUrl());
        workflow.analyze(request);verify(impact).analyze(argThat(r->r.get("projectIds").equals(List.of(1L))));verifyNoInteractions(batches);
    }
    @Test void incompleteOrForeignVersionsCannotExecute() {
        when(catalog.versions("orders","main")).thenReturn(List.of(new RepositoryCatalogClient.Version("b".repeat(40),List.of(1L),List.of())));
        assertThrows(IllegalArgumentException.class,()->workflow.prepare(session,turn,task));verifyNoInteractions(impact,batches);
    }
    @Test void batchExecutionRequiresApprovalAndReusesOriginalChild() {
        task.regressionRequest=workflow.prepare(session,turn,task);
        assertThrows(IllegalArgumentException.class,()->workflow.run(task));verifyNoInteractions(batches);
        task.executionApproved=true;workflow.run(task);verify(batches).start(task.regressionRequest);
        task.childId="existing-batch";workflow.run(task);verify(batches).get("existing-batch");verify(batches,times(1)).start(any());
    }
    @Test void executionUsesTheAnalyzedModuleSnapshotEvenIfCatalogChanges() {
        var source=new Task();source.plan=new TaskPlan(Action.ANALYZE_IMPACT,"impact","goal");source.state="COMPLETED";
        source.regressionRequest=workflow.prepare(session,turn,task);turn.tasks.add(source);
        task.plan=new TaskPlan(Action.RUN_REGRESSION,"run","goal");
        reset(catalog);
        var fixed=workflow.prepare(session,turn,task);assertEquals(List.of(1L),fixed.projectIds());verifyNoInteractions(catalog);
    }
    @Test void workflowPersistsPlanAndWaitsForConfirmationWithoutCallingModel() throws Exception {
        try(var app=AgentWorkspaceTest.open("regression_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=AgentWorkspaceTest.model();var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,model,tools,false);
            try {
                var s=service.create(AgentWorkspaceTest.create(context));
                service.send(s.id,new Send("regression_request_12345",s.revision,"回归",context,List.of(),BuiltinTask.REGRESSION));
                var prepared=workflow.prepare(session,turn,task);
                when(tools.prepareRegression(any(),any(),any())).thenReturn(prepared);
                when(tools.execute(any(),any(),any(),any())).thenAnswer(call->{Task t=call.getArgument(2);return new AgentWorkspaceTools.Result(true,false,t.plan.action()==Action.RUN_REGRESSION?"batch-fixed":null,"result",AgentWorkspaceTest.artifact(t),null);});
                service.advance(s.id,"owner");s=store.get(s.id);
                assertEquals("WAITING_EXECUTION",s.current().state);assertEquals(6,s.current().tasks.size());
                var run=s.current().tasks.get(4);assertNotNull(run.regressionRequest);assertFalse(run.executionApproved);
                verify(tools,never()).execute(any(),any(),argThat(t->t.plan.action()==Action.RUN_REGRESSION));verify(model,never()).workspacePlan(any(),anyMap());
                service.command(s.id,"execute",new Command(s.revision,run.id,null,null));service.advance(s.id,"owner2");
                s=store.get(s.id);assertEquals("READY",s.current().state);assertEquals("batch-fixed",s.current().tasks.get(4).childId);
            } finally {service.close();}
        }
    }

    @Test void reviewGateSurvivesPersistenceAndExecutionUsesOneFrozenSelection() throws Exception {
        try(var app=AgentWorkspaceTest.open("precision_review_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,AgentWorkspaceTest.model(),tools,false);
            try {
                var s=service.create(AgentWorkspaceTest.create(context));
                service.send(s.id,new Send("precision_request_12345",s.revision,"精准测试",context,List.of(),BuiltinTask.REGRESSION));
                var prepared=workflow.prepare(session,turn,task);when(tools.prepareRegression(any(),any(),any())).thenReturn(prepared);
                var frozen=PrecisionSelection.create(prepared,new BusinessTestImpactBridge.Impact(Map.of("coverage","PARTIAL"),List.of(),List.of()),Map.of(),Map.of("complete",false));
                when(tools.preparePrecisionSelection(any(),any())).thenReturn(frozen);
                var reviewed=new java.util.concurrent.atomic.AtomicBoolean(false);
                when(tools.execute(any(),any(),any(),any())).thenAnswer(call->{Task t=call.getArgument(2);return new AgentWorkspaceTools.Result(true,t.plan.action()==Action.FILL_TEST_GAPS && !reviewed.get(),null,"result",AgentWorkspaceTest.artifact(t),null);});
                service.advance(s.id,"first-owner");s=store.get(s.id);assertEquals("WAITING_REVIEW",s.current().state);
                assertEquals("BLOCKED",s.current().tasks.get(3).state);verify(tools,never()).preparePrecisionSelection(any(),any());
                var run=s.current().tasks.get(4);
                final String id=s.id;final long revision=s.revision;
                assertThrows(IllegalArgumentException.class,()->service.command(id,"execute",new Command(revision,run.id,null,null)));
                reviewed.set(true);service.command(s.id,"resume",new Command(s.revision,null,null,null));service.advance(s.id,"second-owner");
                s=store.get(s.id);assertEquals("WAITING_EXECUTION",s.current().state);assertEquals(frozen.digest(),s.current().tasks.get(4).precisionSelection.digest());
                service.command(s.id,"execute",new Command(s.revision,run.id,null,null));service.advance(s.id,"third-owner");
                s=store.get(s.id);assertEquals("READY",s.current().state);assertNull(s.current().delivery);
                verify(tools,times(1)).preparePrecisionSelection(any(),any());
                verify(tools,times(1)).execute(any(),any(),argThat(t->t.plan.action()==Action.RUN_REGRESSION && t.executionApproved && t.precisionSelection.digest().equals(frozen.digest())),any());
            } finally {service.close();}
        }
    }
}
