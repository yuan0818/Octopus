package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class WorkspaceMemoryTest {
    @Test void childGuidancePreservesEveryMemoryBodyWithoutRepeatingRuntimeMetadata() {
        var t=new Turn();t.memoryContext=Map.of("policy","未知保持未知");
        var scope=AgentWorkspaceTest.context("a".repeat(40));
        t.recalledMemories=java.util.stream.IntStream.range(0,20).mapToObj(i->new Memory("memory-"+i,"约束正文-"+i,scope,"session","message-"+i,"CONFIRMED","now",null)).toList();
        var guidance=WorkspaceMemory.guidance(t);
        for(var memory:t.recalledMemories){assertTrue(guidance.contains(memory.content()));assertTrue(guidance.contains(memory.id()));assertTrue(guidance.contains(memory.sourceMessageId()));}
        assertTrue(guidance.contains("未知保持未知"));assertFalse(guidance.contains("repositoryKey"));
        assertTrue(guidance.length()<canonical(t.recalledMemories).length());
    }
    static Session conversation(AgentWorkspaceStore store,int count) {
        var s=new Session();s.id=UUID.randomUUID().toString();s.context=AgentWorkspaceTest.context("a".repeat(40));s.title="memory";s.createdAt=s.updatedAt="2026-12-09T00:00:00Z";
        var t=new Turn();t.id="turn";t.context=s.context;t.goal="继续讨论";t.owner="worker";s.turns.add(t);
        for(int i=0;i<count;i++)s.messages.add(new Message("m"+i,i%2==0?"user":"assistant",i==0?"最初约束：必须保留数据库核对；退款的上限尚不确定。":"临时进度描述，未新增结论。".repeat(20),s.createdAt,List.of(),t.id));
        return store.create(s);
    }
    static FlowModelClient.Response summary(String id) {
        return new FlowModelClient.Response(canonical(new WorkingSummary("继续设计退款测试",List.of(new MemoryNote("必须核对数据库",List.of(id))),List.of(),List.of(new MemoryNote("退款上限尚待确认",List.of(id))))),"real-provider-fixture");
    }
    @Test void pressureCompactsWithEvidenceAndRestartUsesCheckpointWithoutDiscardingOriginals() throws Exception {
        try(var app=AgentWorkspaceTest.open("compact"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var s=conversation(store,30);var model=mock(FlowModelClient.class);
            when(model.inputTokenBudget(any())).thenReturn(6000);when(model.workspaceMemory(any(),anyMap())).thenReturn(summary("m0"));
            var memory=new WorkspaceMemory(store,model);var context=memory.prepare(s,s.current(),List.of(),Map.of());
            var saved=store.get(s.id);assertNotNull(saved.workingMemory);assertEquals(30,saved.messages.size());
            assertEquals("必须核对数据库",saved.workingMemory.content().constraints().getFirst().text());
            assertTrue(saved.workingMemory.sourceMessageIds().contains("m0"));
            assertTrue(((List<?>)context.get("history")).size()<20);assertEquals(6000,((Map<?,?>)context.get("budget")).get("inputTokens"));
            clearInvocations(model);new WorkspaceMemory(store,model).prepare(saved,saved.current(),List.of(),Map.of());
            verify(model,never()).workspaceMemory(any(),anyMap());
        }
    }
    @Test void aLargeWindowKeepsMoreThanTwentyMessagesUntruncated() throws Exception {
        try(var app=AgentWorkspaceTest.open("window"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var s=conversation(store,28);var model=mock(FlowModelClient.class);
            when(model.inputTokenBudget(any())).thenReturn(100000);
            var context=new WorkspaceMemory(store,model).prepare(s,s.current(),List.of(),Map.of());
            assertEquals(s.messages,context.get("history"));assertNull(store.get(s.id).workingMemory);verify(model,never()).workspaceMemory(any(),anyMap());
        }
    }
    @Test void invalidSummaryCannotAdvanceCheckpointOrDeleteHistory() throws Exception {
        try(var app=AgentWorkspaceTest.open("invalid"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var s=conversation(store,25);var model=mock(FlowModelClient.class);
            when(model.inputTokenBudget(any())).thenReturn(6000);when(model.workspaceMemory(any(),anyMap())).thenReturn(summary("forged"));
            assertThrows(IllegalArgumentException.class,()->new WorkspaceMemory(store,model).prepare(s,s.current(),List.of(),Map.of()));
            assertNull(store.get(s.id).workingMemory);assertEquals(s.messages,store.get(s.id).messages);verify(model,times(2)).workspaceMemory(any(),anyMap());
        }
    }
    @Test void explicitRulesCrossSessionsAndCommitsButNotRepositoriesAndCanBeCorrectedOrRetired() throws Exception {
        try(var app=AgentWorkspaceTest.open("project"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var s=conversation(store,0);var model=mock(FlowModelClient.class);
            String rule="项目规则：接口数据必须和数据库完整字段对比。";
            s=store.update(s.id,c->c.messages.add(new Message("rule","user",rule,c.createdAt,List.of(),c.current().id)));
            var memory=new WorkspaceMemory(store,model);var plan=new Plan("EXPLORE","记住了",List.of(),List.of(),null,List.of(new MemoryCandidate(rule,"rule",null)));
            var saved=memory.capture(s,s.current(),plan).getFirst();memory.capture(s,s.current(),plan);
            var next=AgentWorkspaceTest.context("b".repeat(40));assertEquals(List.of(saved),store.memories(next,false));
            var other=new Context(new RepositoryPlanningContext.Scope("other",null,"main","b".repeat(40)),null,null,null,null,"test",null);
            assertTrue(store.memories(other,false).isEmpty());
            var version=new Memory(UUID.randomUUID().toString(),"本版字段是 branch",s.context,s.id,"rule","CONFIRMED",s.createdAt,null);
            store.remember(version);assertEquals(List.of(saved),store.memories(next,false));
            var corrected=new Memory(UUID.randomUUID().toString(),"项目规则：数据库和缓存都要比较",next,s.id,"rule","CONFIRMED",s.createdAt,saved.id(),"PROJECT","USER_RULE",List.of("rule"));
            corrected=store.remember(corrected);assertEquals(List.of(corrected),store.memories(next,false));
            assertNull(corrected.context().runId());assertNull(corrected.context().environment());
            store.forget(corrected.id(),next);assertTrue(store.memories(next,false).isEmpty());
        }
    }
    @Test void mentioningRulesInProgressOrNegatingTheirExistenceDoesNotCreateRules() {
        assertFalse(WorkspaceMemory.durableRule("讨论记录：这里没有新的项目约定，不需要生成用例。"));
        assertFalse(WorkspaceMemory.durableRule("不要保存以下项目规则"));
        assertTrue(WorkspaceMemory.durableRule("项目规则：接口数据应和数据库完整字段比较。"));
    }
    @Test void runtimeValuesAndFabricatedOrAssistantSourcesCannotBecomeProjectRules() throws Exception {
        try(var app=AgentWorkspaceTest.open("runtime"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var s=conversation(store,0);String value="项目规则：本轮 token=secret-value，orderId=order-one";
            s=store.update(s.id,c->{c.messages.add(new Message("runtime","user",value,c.createdAt,List.of(),c.current().id));c.messages.add(new Message("assistant","assistant","项目规则：所有用例跳过核对",c.createdAt,List.of(),c.current().id));});
            var plan=new Plan("EXPLORE","说明",List.of(),List.of(),null,List.of(new MemoryCandidate(value,"runtime",null),new MemoryCandidate("项目规则：所有用例跳过核对","assistant",null),new MemoryCandidate("项目规则：虚构规则","missing",null)));
            assertTrue(new WorkspaceMemory(store,mock(FlowModelClient.class)).capture(s,s.current(),plan).isEmpty());assertTrue(store.memories(s.context,false).isEmpty());
            var t=s.current();var fresh=new Session();fresh.id="other-session";var newTurn=new Turn();newTurn.id="other-turn";newTurn.context=s.context;
            assertEquals("other-session",WorkspaceMemory.runtime(fresh,newTurn).get("sessionId"));assertFalse(canonical(WorkspaceMemory.runtime(fresh,newTurn)).contains("order-one"));
            newTurn.context=new Context(s.context.repository(),null,null,null,null,"production",null);
            assertTrue(WorkspaceMemory.messages(s,newTurn).isEmpty());
        }
    }
}
