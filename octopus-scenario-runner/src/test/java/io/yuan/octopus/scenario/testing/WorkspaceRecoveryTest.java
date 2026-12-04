package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkspaceRecoveryTest {
    @Test void temporaryReadFailureResumesStoredCheckpointWithBoundedAttempts() throws Exception {
        try(var app=AgentWorkspaceTest.open("recovery_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=AgentWorkspaceTest.model();var tools=mock(AgentWorkspaceTools.class);
            try(var service=new AgentWorkspaceService(store,model,tools,false)) {
                var session=service.create(AgentWorkspaceTest.create(AgentWorkspaceTest.context("a".repeat(40))));String id=session.id;
                service.send(id,AgentWorkspaceTest.message(session,"retry_read_12345","查询仓库"));
                when(model.workspacePlan(any(),anyMap())).thenReturn(AgentWorkspaceTest.answer("[{\"action\":\"QUERY_REPOSITORY\",\"goal\":\"查询\",\"reason\":\"取证\"}]"));
                when(tools.execute(any(),any(),any(),any())).thenThrow(new FlowFailure(FlowFailure.Code.CONTEXT_UNAVAILABLE));
                service.advance(id,"worker1");
                assertEquals("QUEUED",store.get(id).current().state);assertEquals(1,store.get(id).current().tasks.getFirst().recoveryAttempts);
                service.advance(id,"before-backoff");verify(tools,times(1)).execute(any(),any(),any(),any());
                for(int attempt=2;attempt<=3;attempt++) {
                    store.update(id,s->s.current().tasks.getFirst().retryAfter=0);
                    service.advance(id,"worker"+attempt);
                }
                assertEquals("FAILED",store.get(id).current().state);assertEquals(2,store.get(id).current().tasks.getFirst().recoveryAttempts);
                verify(tools,times(3)).execute(any(),any(),any(),any());
                // User-initiated resume retains the task and can finish after the external issue is fixed.
                var before=store.get(id);service.command(id,"resume",new Command(before.revision,null,null,null));
                doAnswer(call->new AgentWorkspaceTools.Result(true,false,null,"已读取",AgentWorkspaceTest.artifact(call.getArgument(2)),null)).when(tools).execute(any(),any(),any(),any());
                service.advance(id,"recovered");
                assertEquals("READY",store.get(id).current().state);assertEquals("COMPLETED",store.get(id).current().phase);
                assertFalse(store.get(id).current().tasks.getFirst().policy.observation());
            }
        }
    }
    @Test void onlyRuntimeVerdictsAreObserversAndBusinessRunsAreNeverAutomaticallyRetried() {
        for(var action:Action.values())assertEquals(Set.of(Action.OBSERVE_RUN,Action.OBSERVE_REGRESSION).contains(action),WorkspaceStagePolicy.of(action).observation());
        assertEquals("VALIDATING",WorkspaceStagePolicy.of(Action.CHECK_FLOW).phase());
        assertEquals("REVIEWING",WorkspaceStagePolicy.of(Action.DIAGNOSE_RUN).phase());
        assertFalse(WorkspaceStagePolicy.of(Action.RUN_SCENARIO).automaticRetry());assertFalse(WorkspaceStagePolicy.of(Action.RUN_REGRESSION).automaticRetry());
        assertFalse(WorkspaceStagePolicy.retryable(new FlowFailure(FlowFailure.Code.MODEL_RESPONSE_INVALID)));
    }
}
