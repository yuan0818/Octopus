package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import io.yuan.octopus.infra.common.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class WorkspaceSkillsTest {
    static AgentCapability skill() {
        var base=BuiltinCapabilities.all().stream().filter(c->c.id().equals("QUERY_REPOSITORY")).findFirst().orElseThrow();
        return new AgentCapability("order-knowledge","订单知识","查询订单业务约束",7,"必须区分订单与支付状态",List.of(new AgentCapability.Reference("退款规则","已支付后才可退款","markdown")),base.execution());
    }
    static FlowModelClient.Response plan(String action,String skillId) {
        return new FlowModelClient.Response(TestingJson.canonical(new Plan("EXPLORE","准备查询",List.of(new TaskPlan(Action.valueOf(action),"查询退款","业务目标")),List.of(),skillId)),"fixture");
    }
    @Test void selectedSnapshotSurvivesDisableRestartAndIdempotentRetry() throws Exception {
        String db="skill_snapshot_"+UUID.randomUUID(),id;Send request;
        try(var app=open(db)) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();when(model.workspaceSkills()).thenReturn(List.of(skill()));
            try(var service=new AgentWorkspaceService(store,model,mock(AgentWorkspaceTools.class),false)) {
                var s=service.create(create(context("a".repeat(40))));id=s.id;
                request=new Send("skill_snapshot_request",s.revision,"查退款",s.context,List.of(),null,skill().id(),7L);
                service.send(id,request);when(model.workspaceSkills()).thenReturn(List.of());
                assertEquals(1,service.send(id,request).turns.size());
            }
        }
        try(var app=open(db)) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();when(model.workspaceSkills()).thenReturn(List.of());
            when(model.workspacePlan(any(),anyMap())).thenReturn(plan("QUERY_REPOSITORY",skill().id()));
            var tools=mock(AgentWorkspaceTools.class);
            when(tools.execute(any(),any(),any(),any())).thenAnswer(c->new AgentWorkspaceTools.Result(true,false,null,"回答",artifact(c.getArgument(2)),null));
            try(var service=new AgentWorkspaceService(store,model,tools,false)) {
                service.advance(id,"restarted");var s=store.get(id);assertEquals("READY",s.current().state);assertEquals(7,s.current().skill.revision());
                verify(model,never()).workspaceSkills();
                verify(model).workspacePlan(any(),argThat(c->c.get("skillGuidance").toString().contains("已支付后才可退款")));
                assertThrows(IllegalArgumentException.class,()->service.send(id,new Send("new_disabled_request",s.revision,"继续",s.context,List.of(),null,skill().id(),7L)));
            }
        }
    }
    @Test void naturalDispatchLoadsOnlySelectedInstructionsAndValidatesRealArtifacts() throws Exception {
        try(var app=open("natural_skill_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();when(model.workspaceSkills()).thenReturn(List.of(skill()));
            var requests=new ArrayList<Map<String,Object>>();
            when(model.workspacePlan(any(),anyMap())).thenAnswer(c->{requests.add(new LinkedHashMap<>(c.getArgument(1)));return plan("QUERY_REPOSITORY",skill().id());});
            var tools=mock(AgentWorkspaceTools.class);
            when(tools.execute(any(),any(),any(),any())).thenReturn(new AgentWorkspaceTools.Result(true,false,null,"声称完成但缺少产物",null,null));
            try(var service=new AgentWorkspaceService(store,model,tools,false)) {
                var s=service.create(create(context("a".repeat(40))));service.send(s.id,message(s,"natural_skill_request","退款规则是什么"));service.advance(s.id,"owner");
                assertEquals(2,requests.size());assertFalse(requests.getFirst().containsKey("skillGuidance"));assertTrue(requests.getLast().containsKey("skillGuidance"));
                assertEquals("FAILED",store.get(s.id).current().state);assertTrue(store.get(s.id).current().error.contains("产物"));
                assertEquals(skill(),store.get(s.id).current().skill);
            }
        }
    }
    @Test void unknownStaleMissingContextAndUnauthorizedActionsAreRejected() throws Exception {
        try(var app=open("scope_skill_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();when(model.workspaceSkills()).thenReturn(List.of(skill()));
            var tools=mock(AgentWorkspaceTools.class);
            try(var service=new AgentWorkspaceService(store,model,tools,false)) {
                var s=service.create(create(context("a".repeat(40))));
                for(var revision:List.of(6L,8L))assertThrows(IllegalArgumentException.class,()->service.send(s.id,new Send("stale_skill_request",s.revision,"目标",s.context,List.of(),null,skill().id(),revision)));
                assertThrows(IllegalArgumentException.class,()->service.send(s.id,new Send("unknown_skill_request",s.revision,"目标",s.context,List.of(),null,"shell",null)));
                assertThrows(IllegalArgumentException.class,()->service.send(s.id,new Send("missing_skill_request",s.revision,"目标",null,List.of(),null,skill().id(),7L)));
                assertEquals(0,store.get(s.id).messages.size());
                service.send(s.id,new Send("scope_skill_request",s.revision,"查询",s.context,List.of(),null,skill().id(),7L));
                when(model.workspacePlan(any(),anyMap())).thenReturn(plan("RUN_SCENARIO",skill().id()));
                service.advance(s.id,"owner");assertEquals("FAILED",store.get(s.id).current().state);verify(tools,never()).execute(any(),any(),any(),any());
            }
        }
    }
    @Test void workflowOrderBudgetsAndCurrentTurnOutputsCannotBeBypassed() {
        var skill=skill();var c=skill.execution();
        assertThrows(IllegalArgumentException.class,()->new AgentCapability.Contract("VERIFY","RUN_SCENARIO",List.of("RUN_SCENARIO","OBSERVE_RUN"),List.of(),List.of("OBSERVE_RUN","RUN_SCENARIO"),List.of("RUN"),"检查",2).validate());
        assertThrows(IllegalArgumentException.class,()->new AgentCapability.Contract("VERIFY","RUN_SCENARIO",List.of("RUN_SCENARIO"),List.of(),List.of(),List.of("RUN"),"检查",2).validate());
        var task=new Task();task.id="new-task";task.plan=new TaskPlan(Action.QUERY_REPOSITORY,"查询","目标");
        var turn=new Turn();turn.skill=skill;turn.tasks.add(task);var s=new Session();
        s.artifacts.add(new Artifact("old-task","KNOWLEDGE","旧产物",Map.of(),"now"));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.finish(s,turn));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.result(skill,task,new AgentWorkspaceTools.Result(true,false,null,"完成",s.artifacts.getFirst(),null)));
        s.artifacts.add(artifact(task));assertDoesNotThrow(()->WorkspaceSkillPolicy.finish(s,turn));
        var small=new AgentCapability(skill.id(),skill.name(),skill.description(),7,skill.instructions(),skill.references(),new AgentCapability.Contract(c.intent(),c.primaryAction(),c.allowedActions(),c.requiredContext(),c.workflow(),c.expectedArtifacts(),c.acceptanceCriteria(),1));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(small,new Plan("EXPLORE","查询",List.of(task.plan,task.plan),List.of(),skill.id())));
        turn.goal="查退款";assertTrue(AgentWorkspaceTools.executionGoal(turn,task).contains("已支付后才可退款"));
    }
}
