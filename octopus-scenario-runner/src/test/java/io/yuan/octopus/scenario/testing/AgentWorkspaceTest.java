package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class AgentWorkspaceTest {
    @Test void refiningDesignPreservesOriginalAndNewlySavedFlowWhileRunningOnlyReadOnlyDesign() throws Exception {
        try(var app=open("refine_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,model(),tools,false);
            try {
                var s=service.create(create(context("a".repeat(40))));
                var design=new ApiTestPlanningService.Result("DRAFT","旧结论",s.context.repository(),List.of(
                        new ApiTestPlanningService.Item("T1","任务终态","STATE",List.of(),List.of("查询任务"),List.of("成功终态"),List.of("e1"),"API",List.of())),List.of("状态待查"),List.of(),List.of());
                store.update(s.id,current->{
                    var turn=new Turn();turn.id="original";turn.requestId="original_request_123";turn.context=current.context;turn.state="READY";turn.goal="设计任务用例";turn.createdAt=Instant.now().toString();
                    var task=new Task();task.id="design-task";task.plan=new TaskPlan(Action.DESIGN_CASES,turn.goal,"取证");task.state="COMPLETED";turn.tasks.add(task);
                    current.turns.add(turn);current.artifacts.add(new Artifact(task.id,"CASES","测试设计",design,Instant.now().toString()));
                    current.context=new Context(current.context.repository(),"saved-flow",1,null,null,"test",null);
                });
                var before=store.get(s.id);
                var next=service.command(s.id,"refine-design",new Command(before.revision,"design-task",null,null));
                assertEquals(2,next.turns.size());assertEquals(List.of(Action.DESIGN_CASES),next.current().tasks.stream().map(t->t.plan.action()).toList());
                assertEquals("saved-flow",next.current().context.flowId());assertEquals("saved-flow",next.context.flowId());
                assertEquals(2,next.artifacts.size());assertEquals(canonical(next.artifacts.getFirst().data()),canonical(next.artifacts.getLast().data()));
                when(tools.execute(any(),any(),any(),any())).thenAnswer(call->{Task task=call.getArgument(2);
                    return new AgentWorkspaceTools.Result(true,false,null,"已复核",artifact(task),null);});
                service.advance(s.id,"refine-worker");
                assertEquals("READY",store.get(s.id).current().state);assertEquals("旧结论",read(canonical(store.get(s.id).artifacts.getFirst().data()),ApiTestPlanningService.Result.class).reply());
                verify(tools,times(1)).execute(any(),any(),argThat(t->t.plan.action()==Action.DESIGN_CASES),any());
            } finally {service.close();}
        }
    }
    @Configuration @EnableTransactionManagement static class Transactions {}
    static AnnotationConfigApplicationContext open(String name) throws Exception {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+name+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        try(var in=AgentWorkspaceTest.class.getResourceAsStream("/db/migrations/20261130_agent_workspace.sql")) {
            String sql=new String(Objects.requireNonNull(in).readAllBytes(),StandardCharsets.UTF_8).replace("CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci","");
            for(String statement:sql.split(";"))if(!statement.isBlank())jdbc.execute(statement);
        }
        var app=new AnnotationConfigApplicationContext();app.register(Transactions.class);
        app.registerBean(JdbcTemplate.class,()->jdbc);app.registerBean(DataSourceTransactionManager.class,()->new DataSourceTransactionManager(jdbc.getDataSource()));
        app.registerBean(ContextCredentialCipher.class,()->new ContextCredentialCipher("0123456789abcdef0123456789abcdef"));
        app.registerBean(AgentWorkspaceStore.class);app.refresh();return app;
    }
    static Context context(String commit) {return new Context(new RepositoryPlanningContext.Scope("repo:orders",null,"main",commit),null,null,null,null,"test",null);}
    static Create create(Context c) {return new Create(UUID.randomUUID().toString(),null,c,null);}
    static Send message(Session s,String id,String content) {return new Send(id,s.revision,content,s.context,List.of());}
    static FlowModelClient model() {
        var model=mock(FlowModelClient.class);
        when(model.workspaceSkills()).thenReturn(io.yuan.octopus.infra.common.BuiltinCapabilities.all());return model;
    }
    static Artifact artifact(Task task) {return new Artifact(task.id,io.yuan.octopus.infra.common.AgentCapability.tool(task.plan.action().name()).artifact(),"fixture",Map.of("evidence","fixture"),Instant.now().toString());}
    static FlowModelClient.Response answer(String tasks) {
        String skill=tasks.contains("PLAN_FLOW")?"GENERATE_CASES":"QUERY_REPOSITORY";
        return new FlowModelClient.Response("{\"skillId\":\""+skill+"\",\"intent\":\""+(skill.equals("GENERATE_CASES")?"VERIFY":"EXPLORE")+"\",\"reply\":\"已理解目标\",\"tasks\":"+tasks+",\"memorySuggestions\":[\"退款需支付完成\"]}","fixture");
    }

    @Test void historyAttachmentsFailureRetryAndRequestIdempotencySurviveRestart() throws Exception {
        String db="workspace_"+UUID.randomUUID();String id;
        try(var app=open(db)) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,model,tools,false);
            try {
                var s=service.create(create(context("a".repeat(40))));id=s.id;
                var request=new Send("message_request_12345",s.revision,"规划订单",s.context,List.of(new PlanningDocuments.Document("需求.md",42,"fixture-private-document")));
                service.send(id,request);service.send(id,request);
                assertEquals(1,store.get(id).messages.size());
                assertThrows(IllegalArgumentException.class,()->service.send(id,new Send(request.requestId(),s.revision,"不同目标",s.context,List.of())));
                when(model.workspacePlan(any(),anyMap())).thenThrow(new FlowFailure(FlowFailure.Code.MODEL_UNAVAILABLE));
                service.advance(id,"owner");assertEquals("FAILED",store.get(id).current().state);
                var encrypted=app.getBean(JdbcTemplate.class).queryForObject("select payload from agent_workspace_session where id=?",String.class,id);
                assertFalse(encrypted.contains("fixture-private-document"));assertFalse(encrypted.contains("规划订单"));
            } finally {service.close();}
        }
        try(var app=open(db)) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var service=new AgentWorkspaceService(store,model,mock(AgentWorkspaceTools.class),false);
            try {
                var s=store.get(id);assertEquals("fixture-private-document",s.documents.getFirst().content());
                when(model.workspacePlan(any(),anyMap())).thenReturn(answer("[]"));
                service.command(id,"resume",new Command(s.revision,null,null,null));service.advance(id,"restarted");
                var restored=store.get(id);assertEquals("READY",restored.current().state);assertEquals(2,restored.messages.size());assertEquals(1,restored.turns.size());
                assertEquals("规划订单",restored.messages.getFirst().content());
                assertTrue(store.memories(restored.context,false).isEmpty(),"Model suggestions must not automatically become confirmed memories");
            } finally {service.close();}
        }
    }
    @Test void resumingRetriesFailedReadOnlyChildrenAsNewAttemptsButNeverBusinessExecution() throws Exception {
        try(var app=open("retry_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var service=new AgentWorkspaceService(store,model(),mock(AgentWorkspaceTools.class),false);
            try {
                var s=service.create(create(context("a".repeat(40))));
                store.update(s.id,session->{
                    var turn=new Turn();turn.id=UUID.randomUUID().toString();turn.requestId="request_retry_123456";turn.requestHash="h";turn.goal="审查";
                    turn.context=session.context;turn.createdAt=Instant.now().toString();turn.state="NEEDS_INPUT";
                    for(var action:List.of(Action.REVIEW_CODE,Action.ANALYZE_REPOSITORY,Action.PLAN_FLOW)) {
                        var task=new Task();task.id=UUID.randomUUID().toString();task.plan=new TaskPlan(action,"目标","原因");task.state="BLOCKED";task.childId="child-"+action;turn.tasks.add(task);
                    }
                    session.turns.add(turn);
                });
                var before=store.get(s.id);
                service.command(s.id,"resume",new Command(before.revision,null,null,null));
                var tasks=store.get(s.id).current().tasks;
                assertTrue(tasks.stream().allMatch(task->"PENDING".equals(task.state)));
                for(var task:tasks.subList(0,2)) {assertEquals(1,task.attempt);assertNull(task.childId);}
                assertEquals(0,tasks.get(2).attempt);assertEquals("child-PLAN_FLOW",tasks.get(2).childId);
                assertEquals(tasks.getFirst().id+"-a1",AgentCodeReview.requestId(tasks.getFirst()));
            } finally {service.close();}
        }
    }
    @Test void memoriesAreVersionScopedCorrectableRetiredAndLinkedToRealMessages() throws Exception {
        try(var app=open("memory_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var service=new AgentWorkspaceService(store,model(),mock(AgentWorkspaceTools.class),false);
            try {
                var s=service.create(create(context("a".repeat(40))));s=service.send(s.id,message(s,"memory_message_12345","退款需支付完成"));
                var first=service.remember(s.id,new Remember("退款需支付完成",s.messages.getFirst().id(),null));
                assertEquals(1,store.memories(s.context,false).size());assertTrue(store.memories(context("b".repeat(40)),false).isEmpty());
                assertThrows(IllegalArgumentException.class,()->store.forget(first.id(),context("b".repeat(40))));
                String sessionId=s.id;assertThrows(IllegalArgumentException.class,()->service.remember(sessionId,new Remember("伪造来源","unknown",null)));
                var corrected=service.remember(s.id,new Remember("退款还需订单未关闭",s.messages.getFirst().id(),first.id()));
                assertEquals(List.of(corrected),store.memories(s.context,false));assertEquals(2,store.memories(s.context,true).size());
                store.forget(corrected.id(),s.context);assertTrue(store.memories(s.context,false).isEmpty());
            } finally {service.close();}
        }
    }
    @Test void realExecutionWaitsForExplicitActionAndPersistsItsIdentityAndHiddenProfile() throws Exception {
        try(var app=open("execute_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,model,tools,false);
            try {
                var c=new Context(null,null,null,"scenario-fixed",null,"test",null);
                var s=service.create(create(c));s=service.send(s.id,new Send("execute_message_12345",s.revision,"运行测试并观察",c,List.of(),BuiltinTask.RUN_SCENARIO));
                when(model.workspacePlan(any(),anyMap())).thenReturn(new FlowModelClient.Response(canonical(new Plan("VERIFY","运行并观察",List.of(new TaskPlan(Action.RUN_SCENARIO,"运行","回归"),new TaskPlan(Action.OBSERVE_RUN,"观察","检查证据")),List.of())),"fixture"));
                service.advance(s.id,"worker1");var waiting=store.get(s.id);assertEquals("WAITING_EXECUTION",waiting.current().state);
                verify(tools,never()).execute(any(),any(),any(),any());verify(tools,never()).executionProfile(any(),any());
                when(tools.executionProfile(any(),any())).thenReturn(new TestingModel.ExecutionProfile(Map.of(),Map.of("private","fixture-secret"),Map.of(),"test"));
                when(tools.execute(any(),any(),any(),any())).thenAnswer(call->{Task task=call.getArgument(2);return new AgentWorkspaceTools.Result(task.childId!=null,false,"run-persisted",task.childId==null?"进行中":"已结束",artifact(task),null);});
                service.command(s.id,"execute",new Command(waiting.revision,waiting.current().tasks.getFirst().id,null,null));service.advance(s.id,"worker2");
                var checkpoint=store.get(s.id);assertEquals("run-persisted",checkpoint.current().tasks.getFirst().childId);
                assertEquals("scenario-fixed",checkpoint.current().tasks.getFirst().executionScenarioId);
                var publicJson=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(checkpoint);
                assertFalse(publicJson.contains("fixture-secret"));assertFalse(publicJson.contains("executionProfile"));
                assertEquals("fixture-secret",checkpoint.current().tasks.getFirst().executionProfile.initialContext().get("private"));
                service.advance(s.id,"worker3");verify(model,never()).workspacePlan(any(),anyMap());
                verify(tools,times(1)).executionProfile(any(),any());
            } finally {service.close();}
        }
    }
    @Test void oldTaskFinishingAfterNewGoalCannotReplaceCurrentDraft() throws Exception {
        try(var app=open("steer_"+UUID.randomUUID());var executor=Executors.newSingleThreadExecutor()) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,model,tools,false);
            try {
                var s=service.create(create(context("a".repeat(40))));s=service.send(s.id,message(s,"old_goal_request_12345","先规划下单"));String id=s.id;
                when(model.workspacePlan(any(),anyMap())).thenReturn(answer("[{\"action\":\"PLAN_FLOW\",\"goal\":\"下单\",\"reason\":\"新链路\"}]"));
                var started=new CountDownLatch(1);var finish=new CountDownLatch(1);
                var candidate=new OrderedFlowPlanningService.Candidate(TestingFixtures.flow(),null,"fixture",List.of(),"hash",List.of(),null);
                when(tools.execute(any(),any(),any(),any())).thenAnswer(call->{started.countDown();assertTrue(finish.await(5,TimeUnit.SECONDS));return new AgentWorkspaceTools.Result(true,false,null,"旧规划完成",artifact(call.getArgument(2)),candidate);});
                var job=executor.submit(()->service.advance(id,"old-worker"));assertTrue(started.await(5,TimeUnit.SECONDS));
                var current=store.get(id);service.command(id,"pause",new Command(current.revision,null,null,null));
                current=store.get(id);service.send(id,message(current,"new_goal_request_12345","现在先讨论退款"));
                finish.countDown();job.get(5,TimeUnit.SECONDS);
                var restored=store.get(id);assertEquals("现在先讨论退款",restored.current().goal);assertNull(restored.draft);
                assertNotNull(restored.turns.getFirst().draft,"Completed old output remains attached to the old turn");
            } finally {service.close();}
        }
    }
    @Test void staleWindowCannotChangeContextAndOneWorkerClaimsEachTurn() throws Exception {
        try(var app=open("claim_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var service=new AgentWorkspaceService(store,model,mock(AgentWorkspaceTools.class),false);
            try {
                var s=service.create(create(null));service.send(s.id,message(s,"claim_request_12345","讨论需求"));
                assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,()->service.command(s.id,"rename",new Command(0,null,"错误更新",null)));
                store.update(s.id,current->{current.current().owner="other-worker";current.current().leaseUntil=System.currentTimeMillis()+30000;});
                service.advance(s.id,"duplicate-worker");verifyNoInteractions(model);
                assertEquals(1,store.get(s.id).revision);
            } finally {service.close();}
        }
    }
    @Test void planningRejectsUnknownActionsInvalidBudgetsAndRepeatedExecution() {
        assertThrows(IllegalArgumentException.class,()->AgentWorkspaceService.validatePlan(answer("[{\"action\":\"SHELL\",\"goal\":\"x\",\"reason\":\"x\"}]").content()));
        var task=new TaskPlan(Action.RUN_SCENARIO,"run","regression");
        assertThrows(IllegalArgumentException.class,()->AgentWorkspaceService.validatePlan(canonical(new Plan("VERIFY","计划",List.of(task,task),List.of()))));
        assertThrows(IllegalArgumentException.class,()->AgentWorkspaceService.validatePlan("x".repeat(40001)));
    }
    @Test void builtinChoiceIsDurableIdempotentAndConstrainsDelegation() throws Exception {
        try(var app=open("builtin_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var tools=mock(AgentWorkspaceTools.class);
            var service=new AgentWorkspaceService(store,model,tools,false);
            try {
                var s=service.create(create(context("a".repeat(40))));
                var request=new Send("builtin_request_12345",s.revision,"查询订单背景",s.context,List.of(new PlanningDocuments.Document("需求.md",10,"订单背景")),BuiltinTask.QUERY_REPOSITORY);
                service.send(s.id,request);service.send(s.id,request);
                assertThrows(IllegalArgumentException.class,()->service.send(s.id,new Send(request.requestId(),s.revision,request.content(),s.context,request.documents(),BuiltinTask.ANALYZE_REPOSITORY)));
                var restored=store.get(s.id);assertEquals(1,restored.turns.size());assertEquals(BuiltinTask.QUERY_REPOSITORY,restored.current().builtinTask);
                assertEquals(s.context,restored.current().context);assertEquals("订单背景",restored.current().documents.getFirst().content());
                when(model.workspacePlan(any(),anyMap())).thenReturn(answer("[{\"action\":\"RUN_SCENARIO\",\"goal\":\"越界执行\",\"reason\":\"错误\"}]"),answer("[{\"action\":\"QUERY_REPOSITORY\",\"goal\":\"订单背景\",\"reason\":\"用户委派\"}]"));
                when(tools.execute(any(),any(),any(),any())).thenAnswer(call->new AgentWorkspaceTools.Result(true,false,null,"已有背景",artifact(call.getArgument(2)),null));
                service.advance(s.id,"builtin-worker");
                var finished=store.get(s.id);assertEquals("READY",finished.current().state);assertEquals(Action.QUERY_REPOSITORY,finished.current().tasks.getFirst().plan.action());
                verify(model,times(2)).workspacePlan(any(),argThat(c->c.get("builtinTask") instanceof Map<?,?> selected && "QUERY_REPOSITORY".equals(selected.get("id"))));
                verify(tools,times(1)).execute(any(),any(),argThat(t->t.plan.action()==Action.QUERY_REPOSITORY),any());
                var next=service.send(s.id,message(finished,"ordinary_request_12345","继续讨论需求"));
                assertNull(next.current().builtinTask,"A prior round's delegation must not silently select the next task");
                assertEquals(BuiltinTask.QUERY_REPOSITORY,next.turns.getFirst().builtinTask);
            } finally {service.close();}
        }
    }
    @Test void builtinContextAndUnknownChoicesAreRejectedBeforeSaving() throws Exception {
        try(var app=open("builtin_context_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);
            var service=new AgentWorkspaceService(store,model(),mock(AgentWorkspaceTools.class),false);
            try {
                var s=service.create(create(null));
                for(var task:BuiltinTask.values())assertThrows(IllegalArgumentException.class,()->service.send(s.id,new Send("missing_context_12345",s.revision,"任务",s.context,List.of(),task)));
                assertTrue(store.get(s.id).messages.isEmpty());assertEquals(0,store.get(s.id).revision);
                var c=new Context(null,null,null,null,"existing-run","test",null);
                var sent=service.send(s.id,new Send("task_only_request_12345",s.revision,"",c,List.of(),BuiltinTask.DIAGNOSE_RUN));
                assertEquals(BuiltinTask.DIAGNOSE_RUN,sent.current().builtinTask);assertTrue(sent.current().goal.contains("诊断运行"));
            } finally {service.close();}
        }
        assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,()->new com.fasterxml.jackson.databind.ObjectMapper().readValue("{\"builtinTask\":\"SHELL\"}",Send.class));
    }
    @Test void everyBuiltinTaskHasACodeOwnedCapabilityWithTheSameScope() {
        var capabilities=new HashMap<String,io.yuan.octopus.infra.common.AgentCapability>();
        io.yuan.octopus.infra.common.BuiltinCapabilities.all().forEach(c->capabilities.put(c.id(),c));
        for(var task:BuiltinTask.values()) {
            var capability=capabilities.get(task.name());
            if(Set.of(BuiltinTask.CREATE_FLOW,BuiltinTask.EVOLVE_FLOW,BuiltinTask.FILL_FLOW).contains(task)) {assertNull(capability);continue;}
            assertNotNull(capability,task.name());
            assertEquals(task.intent,capability.execution().intent(),task.name());
            assertEquals(task.primaryAction.name(),capability.execution().primaryAction(),task.name());
            assertEquals(task.allowedActions.stream().map(Enum::name).collect(java.util.stream.Collectors.toSet()),
                    new HashSet<>(capability.execution().allowedActions()),task.name());
        }
    }
    @Test void legacyEntryRunsUnifiedPipelineAndResumesGenerationWithoutReplanningOrAutoAdoption() throws Exception {
        try(var app=open("unified_"+UUID.randomUUID())) {
            var store=app.getBean(AgentWorkspaceStore.class);var model=model();var tools=mock(AgentWorkspaceTools.class);
            var scoped=context("a".repeat(40));var c=new Context(scoped.repository(),null,null,null,null,null,null);
            var candidate=new OrderedFlowPlanningService.Candidate(TestingFixtures.flow(),new OrderedFlowPlanningService.Plan("测试",List.of(),List.of(),List.of("需配置环境")),"model",List.of(),"hash",List.of(),null);
            when(model.workspacePlan(any(),anyMap())).thenReturn(new FlowModelClient.Response(canonical(new Plan("VERIFY","生成用例",List.of(new TaskPlan(Action.GENERATE_CASES,"业务覆盖","目标")),List.of(),"GENERATE_CASES")),"model"));
            when(tools.execute(any(),any(),any(),any())).thenAnswer(call->{
                Task task=call.getArgument(2);
                if(task.plan.action()==Action.GENERATE_CASES && task.childId==null)return new AgentWorkspaceTools.Result(false,false,"stable-child","生成中",null,null);
                return new AgentWorkspaceTools.Result(true,false,task.childId,"已生成待审阅设计",artifact(task),Set.of(Action.PLAN_FLOW,Action.GENERATE_CASES).contains(task.plan.action())?candidate:null);
            });
            String id;
            try(var service=new AgentWorkspaceService(store,model,tools,false)) {
                var s=service.create(create(c));id=s.id;
                var request=new Send("legacy_create_123456",s.revision,"生成订单用例",c,List.of(),BuiltinTask.CREATE_FLOW);
                service.send(id,request);service.send(id,request);service.advance(id,"first");
                var checkpoint=store.get(id);assertEquals(BuiltinTask.GENERATE_CASES,checkpoint.current().builtinTask);
                assertEquals(1,checkpoint.turns.size());assertEquals("RUNNING",checkpoint.current().state);
                assertEquals(List.of(Action.GENERATE_API_DOCS,Action.DESIGN_CASES,Action.PLAN_FLOW,Action.GENERATE_CASES,Action.CHECK_FLOW),checkpoint.current().tasks.stream().map(t->t.plan.action()).toList());
                assertEquals("stable-child",checkpoint.current().tasks.get(3).childId);assertNotNull(checkpoint.draft);
            }
            clearInvocations(model);
            try(var service=new AgentWorkspaceService(store,model,tools,false)) {
                service.advance(id,"restarted");var finished=store.get(id);
                assertEquals("READY",finished.current().state);assertTrue(finished.current().tasks.stream().allMatch(t->"COMPLETED".equals(t.state)));
                assertNotNull(finished.draft);assertNull(finished.applied);
                verify(model,never()).workspacePlan(any(),anyMap());verify(tools,never()).apply(any());verify(tools,never()).executionProfile(any(),any());
                verify(tools,times(1)).execute(any(),any(),argThat(t->t.plan.action()==Action.GENERATE_CASES && "stable-child".equals(t.childId)),any());
            }
        }
    }
    @Test void selectedTaskAllowsClarificationButCannotBeSubstitutedOrEscalated() {
        // Built-in tasks are enforced through their code-owned capability contract (same ID as the BuiltinTask).
        var diagnose=io.yuan.octopus.infra.common.BuiltinCapabilities.all().stream().filter(c->c.id().equals(BuiltinTask.DIAGNOSE_RUN.name())).findFirst().orElseThrow();
        var clarification=new Plan("DIAGNOSE","需要补充日志",List.of(),List.of());
        assertEquals(clarification,WorkspaceSkillPolicy.plan(diagnose,clarification));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(diagnose,new Plan("DIAGNOSE","运行",List.of(new TaskPlan(Action.RUN_SCENARIO,"运行","错误")),List.of())));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(diagnose,new Plan("DIAGNOSE","只观察",List.of(new TaskPlan(Action.OBSERVE_RUN,"观察","遗漏诊断")),List.of())));
        assertThrows(IllegalArgumentException.class,()->WorkspaceSkillPolicy.plan(diagnose,new Plan("CREATE","切换任务",List.of(),List.of())));
        assertThrows(IllegalArgumentException.class,()->AgentWorkspaceService.validateBuiltinContext(BuiltinTask.CREATE_FLOW,context("a".repeat(40)),TestingFixtures.flow()));
        assertThrows(IllegalArgumentException.class,()->AgentWorkspaceService.validateBuiltinContext(BuiltinTask.CREATE_FLOW,context("partial-commit"),null));
    }
}
