package io.yuan.octopus.review.service;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import io.yuan.octopus.infra.memory.service.MemoryManager;
import io.yuan.octopus.infra.memory.model.ReviewSession;
import io.yuan.octopus.review.dto.ReviewRequest;
import io.yuan.octopus.review.controller.ReviewController;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class ReviewAsyncTaskTest {
    ReviewOrchestrator orchestrator(MemoryManager memory) {return new ReviewOrchestrator(memory,null,null,null,null,null,null,null,null,null,null);}
    @Test void asynchronousStatusAllowsAbsentError() {
        var service=mock(ReviewOrchestrator.class);when(service.getSessionStatus("r1")).thenReturn(new ReviewOrchestrator.ReviewSessionStatus("r1","PENDING",null,null));
        var result=new ReviewController(service,null).getReview("r1");assertTrue(result.success());assertEquals("PENDING",((Map<?,?>)result.data()).get("status"));
    }
    @Test void duplicateSubmissionDoesNotRestartReviewAndLostProcessIsExplicit() throws Exception {
        var memory=mock(MemoryManager.class);when(memory.getSessionById(anyString())).thenReturn(Optional.empty());
        // The first submission inserts the session; afterwards the row exists, as the primary key guarantees.
        when(memory.createSessionIfAbsent(any(),any(),any(),any(),any(),any(),any(),any(),any(),any())).thenReturn(true,false);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(memory.buildProjectContext(anyString(),anyString())).thenAnswer(c->{entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));throw new IllegalStateException("fixture source unavailable");});
        var service=orchestrator(memory);var request=new ReviewRequest();request.setRequestId("agent-task");request.setProjectId(11L);request.setClassName("demo.Controller");request.setMethodName("submit");
        String id=service.startAsync(request);try {assertTrue(entered.await(3,TimeUnit.SECONDS));assertEquals(id,service.startAsync(request));verify(memory,times(1)).buildProjectContext(anyString(),anyString());}finally{release.countDown();}
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!service.getSessionStatus(id).getStatus().equals("FAILED")&&System.nanoTime()<deadline)Thread.sleep(10);
        assertEquals("FAILED",service.getSessionStatus(id).getStatus());assertEquals("fixture source unavailable",service.getSessionStatus(id).getError());
        var persisted=new ReviewSession();persisted.setStatus("PENDING");when(memory.getSessionById(id)).thenReturn(Optional.of(persisted));
        var restarted=orchestrator(memory);assertEquals("FAILED",restarted.getSessionStatus(id).getStatus());assertTrue(restarted.getSessionStatus(id).getError().contains("中断"));assertEquals(id,restarted.startAsync(request));
        verify(memory,atLeastOnce()).transitionSession(eq(id),eq(Set.of("PENDING","IN_PROGRESS")),eq("FAILED"),eq(ReviewOrchestrator.INTERRUPTED));
        verify(memory,times(1)).buildProjectContext(anyString(),anyString());
    }
    @Test void startupMarksSessionsOfThePreviousProcessAsInterrupted() {
        var memory=mock(MemoryManager.class);
        orchestrator(memory).failInterruptedReviews();
        verify(memory).failInterruptedSessions(eq(ReviewOrchestrator.INTERRUPTED),any());
    }
    @Test void aConcurrentDuplicateInsertReturnsTheExistingSession() {
        var memory=mock(MemoryManager.class);
        when(memory.createSessionIfAbsent(any(),any(),any(),any(),any(),any(),any(),any(),any(),any())).thenThrow(new IllegalStateException("duplicate key"));
        when(memory.getSessionById(anyString())).thenReturn(Optional.of(new ReviewSession()));
        var request=new ReviewRequest();request.setRequestId("agent-task");request.setProjectId(11L);request.setClassName("demo.Controller");request.setMethodName("submit");
        var service=orchestrator(memory);String id=service.startAsync(request);
        assertTrue(id.startsWith("rev_agent_"));
        verify(memory,never()).buildProjectContext(anyString(),anyString());
    }
    @Test void completedReportSurvivesRestart() {
        var memory=mock(MemoryManager.class);var saved=new ReviewSession();saved.setStatus("COMPLETED");saved.setFullReport("{\"sessionId\":\"r1\",\"issues\":[]}");when(memory.getSessionById("r1")).thenReturn(Optional.of(saved));
        var state=orchestrator(memory).getSessionStatus("r1");assertEquals("COMPLETED",state.getStatus());assertEquals("r1",state.getResponse().getSessionId());
    }
}
