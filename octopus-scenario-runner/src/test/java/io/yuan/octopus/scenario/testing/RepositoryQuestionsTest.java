package io.yuan.octopus.scenario.testing;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.RepositoryAnalysisService.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

class RepositoryQuestionsTest {
    static Request request(){return new Request("repo:questions","main","a".repeat(40),null,"fixture");}
    static Report report(){return new Report("背景",List.of(),List.of(new Rule("缓存","DATA_FLOW","缓存策略",List.of("api"),List.of(),List.of("source"),List.of("缓存多久过期？"))),List.of("缓存多久过期？","失败是否重试？"));}
    static Run ready(RepositoryAnalysisStore store) {
        var run=store.start(request());store.update(id(run.request),null,r->{r.state="READY";r.report=report();});return store.get(id(run.request));
    }
    @Test void questionIdentitySurvivesReorderingButDoesNotCrossTasks() {
        var report=report();var original=RepositoryQuestions.questions("one",report,null);
        assertEquals(2,original.size());assertEquals(List.of("缓存"),original.getFirst().relatedRules());
        var reordered=new Report(report.summary(),report.modules(),report.rules(),List.of("失败是否重试？","缓存多久过期？"));
        assertEquals(original.getFirst().id(),RepositoryQuestions.questions("one",reordered,null).getLast().id());
        assertNotEquals(original.getFirst().id(),RepositoryQuestions.questions("two",report,null).getFirst().id());
    }
    @Test void repliesPersistEncryptedWithoutChangingReportStateOrRequiringAllAnswers() {
        var fixture=new JpaChainWorkspaceStoreTest();String db="questions_"+UUID.randomUUID(),taskId,questionId,at;
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);var run=ready(store);taskId=run.taskId;
            var q=RepositoryQuestions.questions(run).getFirst();questionId=q.id();
            // Adoption and use are possible before any reply, and remain possible with partial replies.
            assertEquals(taskId,store.adopt(taskId).run().taskId);
            var saved=store.reply(taskId,q.id(),new RepositoryQuestions.Save("private-user-clarification: 120 秒",null));at=saved.getFirst().reply().updatedAt();
            assertNull(saved.getLast().reply());assertEquals(run.updatedAt,store.task(taskId).run().updatedAt);
            assertEquals(canonical(run.report),canonical(store.task(taskId).run().report));assertEquals("READY",store.adopted(id(request())).run().state);
            assertFalse(app.getBean(RepositoryAnalysisHistoryRepository.class).findById(taskId).orElseThrow().snapshotEncrypted.contains("private-user-clarification"));
            assertThrows(IllegalArgumentException.class,()->store.reply(taskId,q.id(),new RepositoryQuestions.Save("stale",null)));
            assertThrows(IllegalArgumentException.class,()->store.reply(taskId,"foreign-question",new RepositoryQuestions.Save("x",null)));
            assertThrows(IllegalArgumentException.class,()->store.reply(taskId,q.id(),new RepositoryQuestions.Save("x".repeat(4001),at)));
        }
        try(var app=fixture.open(db)) {
            var store=app.getBean(RepositoryAnalysisStore.class);
            assertEquals("private-user-clarification: 120 秒",RepositoryQuestions.questions(store.task(taskId).run()).getFirst().reply().answer());
            var changed=store.reply(taskId,questionId,new RepositoryQuestions.Save("180 秒",at));
            assertEquals("180 秒",changed.getFirst().reply().answer());
            assertNull(store.reply(taskId,questionId,new RepositoryQuestions.Save("",changed.getFirst().reply().updatedAt())).getFirst().reply());
            assertEquals("READY",store.adopted(id(request())).run().state);
        }
    }
    @Test void concurrentRepliesAndArchivedEditsDoNotOverwriteEachOtherOrTheNewRun() throws Exception {
        var fixture=new JpaChainWorkspaceStoreTest();
        try(var app=fixture.open("question_concurrency_"+UUID.randomUUID());var pool=Executors.newFixedThreadPool(2)) {
            var store=app.getBean(RepositoryAnalysisStore.class);var run=ready(store);var questions=RepositoryQuestions.questions(run);
            var next=store.start(new Request(request().repositoryKey(),"main",request().commitId(),null,"fixture",true));
            String nextSnapshot=canonical(store.get(id(request())));var gate=new CountDownLatch(1);
            var futures=questions.stream().map(q->pool.submit(()->{gate.await();store.reply(run.taskId,q.id(),new RepositoryQuestions.Save(q.question()+" 用户补充",null));return true;})).toList();
            gate.countDown();for(var future:futures)assertTrue(future.get(20,TimeUnit.SECONDS));
            assertTrue(RepositoryQuestions.questions(store.task(run.taskId).run()).stream().allMatch(q->q.reply()!=null));
            assertEquals(nextSnapshot,canonical(store.get(id(request()))));assertEquals("QUEUED",store.task(next.taskId).run().state);
            assertEquals("READY",store.adopt(run.taskId).run().state);
            assertThrows(IllegalArgumentException.class,()->store.reply(next.taskId,questions.getFirst().id(),new RepositoryQuestions.Save("foreign",null)));
        }
    }
    @Test void backgroundChatReceivesOptionalUserRepliesAndPreservesUnansweredItems() {
        var analysis=mock(RepositoryAnalysisService.class);var catalog=mock(RepositoryCatalogClient.class);var model=mock(FlowModelClient.class);
        var qs=RepositoryQuestions.questions("task",report(),null);String qid=qs.getFirst().id();
        var view=new View("scope","READY",request(),"fixture","now","now",report(),List.of(),List.of(),null,null,"task",
            RepositoryQuestions.questions("task",report(),Map.of(qid,new RepositoryQuestions.Reply("120 秒","now"))));
        when(analysis.adopted(any())).thenReturn(new AdoptedBackground(view,"now"));
        when(model.repositoryChat(any(),anyMap())).thenAnswer(call->{
            var context=(Map<?,?>)call.getArgument(1);var clarifications=(Map<?,?>)context.get("clarifications");
            assertEquals(List.of("失败是否重试？"),clarifications.get("unansweredQuestions"));
            assertTrue(canonical(clarifications.get("userReplies")).contains("120 秒"));
            assertTrue(canonical(clarifications.get("userReplies")).contains("USER_PROVIDED"));
            assertTrue(clarifications.get("policy").toString().contains("不得因此暂停任务"));
            return new FlowModelClient.Response(canonical(new RepositoryKnowledgeChat.Answer("根据用户补充为 120 秒",List.of())),"fixture");
        });
        var chat=new RepositoryKnowledgeChat(analysis,mock(ProjectContextService.class),catalog,model);
        assertTrue(chat.chat(new RepositoryKnowledgeChat.Request(request(),"api","继续说明缓存",List.of())).answer().contains("120 秒"));
        verify(analysis,never()).start(any());
    }
    @Test void agentMemoryRefreshSupersedesEditedAndWithdrawnAnswersWithoutCrossingVersions() throws Exception {
        try(var app=AgentWorkspaceTest.open("question_memory_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var analysis=mock(RepositoryAnalysisService.class);
            var tools=new AgentWorkspaceTools(null,null,null,null,null,null,null,null,analysis,null,null,null,null);
            var context=AgentWorkspaceTest.context("a".repeat(40));
            String qid=RepositoryQuestions.questions("task",report(),null).getFirst().id();
            for(String answer:List.of("120 秒","180 秒","")) {
                var replies=answer.isEmpty()?Map.<String,RepositoryQuestions.Reply>of():Map.of(qid,new RepositoryQuestions.Reply(answer,java.time.Instant.now().toString()));
                var view=new View("scope","READY",request(),"fixture","now","now",report(),List.of(),List.of(),null,null,"task",RepositoryQuestions.questions("task",report(),replies));
                when(analysis.reference(any(),any(),any(),any())).thenReturn(view);
                store.synchronizeFacts(context,tools.projectFacts(context));
                var memories=store.memories(context,false).stream().filter(m->m.kind().equals("USER_BACKGROUND")).toList();
                assertEquals(1,memories.size());String content=memories.getFirst().content();
                if(!answer.isEmpty())assertTrue(content.contains(answer));
                if(!answer.equals("120 秒"))assertFalse(content.contains("120 秒"));
                if(answer.isEmpty()){assertFalse(content.contains("180 秒"));assertTrue(content.contains("不得从旧会话或摘要恢复已撤回的答案"));}
                assertTrue(store.memories(AgentWorkspaceTest.context("b".repeat(40)),false).isEmpty());
            }
        }
    }
}
