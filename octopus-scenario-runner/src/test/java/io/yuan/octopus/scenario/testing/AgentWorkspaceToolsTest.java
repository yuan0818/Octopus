package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import io.yuan.octopus.scenario.generation.CaseGenerationService;

class AgentWorkspaceToolsTest {
    @Test void existingFlowStillInvestigatesDocumentationBeforeAdaptingItsContracts() {
        tools.documentation=mock(ApiDocumentationService.class);tools.contracts=mock(FlowContractService.class);
        var session=new Session();session.baseline=TestingFixtures.flow();
        var turn=new Turn();turn.context=new Context(null,null,null,null,null,"test",null);turn.goal="补齐现有链路文档";
        turn.skill=io.yuan.octopus.infra.common.BuiltinCapabilities.all().stream().filter(c->c.id().equals("GENERATE_CASES")).findFirst().orElseThrow();
        var task=new Task();task.id="document-task";task.plan=new TaskPlan(Action.GENERATE_API_DOCS,turn.goal,"读取契约");
        var issue=new SourceToolIssue.Detail("CONTRACT_SOURCE_MISSING","verify",false,"缺少源码",List.of("READ_FILE"));
        var valid=new ApiDocumentationService.Entry(TestingFixtures.login(),null,null,"COMPLETE",List.of(),List.of());
        var failed=new ApiDocumentationService.Entry(TestingFixtures.verify(),null,null,"UNRESOLVED",List.of(),List.of(),issue);
        when(tools.documentation.generate(any(),any(),any(),any())).thenReturn(new ApiDocumentationService.Generated("digest",null,1,List.of(valid,failed),Map.of(),List.of()));
        var result=tools.execute(session,turn,task);
        assertTrue(result.done());assertFalse(result.needsInput());assertNull(result.draft());
        assertEquals(1L,((Map<?,?>)result.artifact().data()).get("unresolvedCount"));
        verify(tools.documentation).generate(argThat(r->r.scope()==null && r.operationRefs().containsAll(List.of(TestingFixtures.login().ref(),TestingFixtures.verify().ref()))),any(),any(),any());
        verifyNoInteractions(tools.contracts,execution);
    }
    @Test void fillingKeepsOriginalVersionAndBusinessGoalWhenPlannerShortensTheSubtask() {
        var turn = new Turn(); turn.goal = "按提交 abcdef123456 验证分析任务完成后的同版本产物";
        var task = new Task(); task.plan = new TaskPlan(Action.FILL_FLOW, "补全", "补全参数和预期");
        var goal = AgentWorkspaceTools.executionGoal(turn, task);
        assertTrue(goal.contains(turn.goal)); assertTrue(goal.contains(task.plan.goal()));
    }
    @Test void repositoryOnlyGenerationUsesSourcePlanningWithoutExecutionOrSavedFlow() {
        tools.apiTestPlanning=mock(ApiTestPlanningService.class);
        tools.projectContexts=mock(ProjectContextService.class);
        when(tools.projectContexts.modelContext(anyString(),eq("orders"),eq("test"))).thenReturn(Map.of("baseUrlConfigured",true,"variables",List.of(Map.of("key","analysis.projectPath","type","string"))));
        var turn=repositoryTurn();turn.goal="/api/analysis/local 生成测试项";turn.documents=List.of();
        when(tools.apiTestPlanning.generate(any(),anyString(),any(),anyList(),anyMap(),any(),any())).thenReturn(new ApiTestPlanningService.Result("DRAFT","已取证",turn.context.repository(),
                List.of(new ApiTestPlanningService.Item("T1","提交","NORMAL",List.of(),List.of("提交"),List.of("创建任务"),List.of("source"),"API",List.of())),List.of(),List.of(),List.of()));
        var task=new Task();task.id="test";task.plan=new TaskPlan(Action.GENERATE_CASES,"生成测试项","目标");
        var result=tools.execute(new Session(),turn,task);
        assertEquals("CASES",result.artifact().kind());assertFalse(result.needsInput());assertTrue(result.done());
        verify(tools.projectContexts).modelContext(eq(turn.context.repository().repositoryKey()),eq(""),eq(turn.context.environment()));
        verify(tools.apiTestPlanning).generate(any(),anyString(),any(),anyList(),argThat(c->
                "test".equals(c.get("environment")) && TestingJson.canonical(c.get("configuredContexts")).contains("analysis.projectPath")),any(),any());
        verifyNoInteractions(execution,runs,defaults);
    }
    final BusinessTestExecutionService execution=mock(BusinessTestExecutionService.class);
    final BusinessTestRunRepository runs=mock(BusinessTestRunRepository.class);
    final ExecutionDefaultsService defaults=mock(ExecutionDefaultsService.class);
    final RepositoryAnalysisService analysis=mock(RepositoryAnalysisService.class);
    final FlowChainService chains=mock(FlowChainService.class);
    final CaseGenerationService cases=mock(CaseGenerationService.class);
    @Test void generatedCasesDoNotPreventConfirmingReviewedFillButChangedOraclesDo() {
        var base=TestingFixtures.flow();var points=new ArrayList<>(base.testPoints());
        points.add(new TestingModel.TestPoint("extra","新增覆盖",List.of(),Map.of(),Map.of(),null));
        var draft=new TestingModel.Flow(base.flowId(),base.revision(),base.name(),base.initialContext(),base.nodes(),base.dependencies(),base.stateModels(),points,base.steps(),base.cleanup());
        assertTrue(AgentWorkspaceTools.containsFilledFlow(draft,base));
        points.removeFirst();
        assertFalse(AgentWorkspaceTools.containsFilledFlow(draft,base),"Removed or changed original test points must not confirm old fill memories");
    }
    final AgentWorkspaceTools tools=new AgentWorkspaceTools(mock(BusinessKnowledgeStore.class),mock(OrderedFlowPlanningService.class),
            chains,mock(ScenarioPlanner.class),execution,defaults,runs,mock(RunTriageService.class),
            analysis,mock(RepositoryKnowledgeChat.class),mock(RepositoryCatalogClient.class),cases,mock(AgentRegressionWorkflow.class));
    @Test void unifiedGenerationReturnsReviewableDraftWithoutOverwritingManualCasesOrRunningRequests() {
        var base=TestingFixtures.flow();var session=new Session();session.baseline=base;
        var turn=new Turn();turn.context=new Context(null,null,null,null,null,null,null);turn.goal="扩展测试覆盖";
        turn.skill=io.yuan.octopus.infra.common.BuiltinCapabilities.all().stream().filter(c->c.id().equals("GENERATE_CASES")).findFirst().orElseThrow();
        var task=new Task();task.id="generation-task-1234";task.plan=new TaskPlan(Action.GENERATE_CASES,turn.goal,"复用结构");
        var incoming=new TestingModel.TestPoint("new_case","新边界",base.testPoints().getFirst().covers(),Map.of(),Map.of(),null);
        var ready=mock(CaseGenerationService.CandidateView.class);when(ready.intentId()).thenReturn("new");when(ready.status()).thenReturn("READY_FOR_REVIEW");
        var blocked=mock(CaseGenerationService.CandidateView.class);when(blocked.status()).thenReturn("BLOCKED");when(blocked.title()).thenReturn("数据缺失");when(blocked.reasons()).thenReturn(List.of("需要订单数据"));
        var child=mock(CaseGenerationService.TaskView.class);when(child.id()).thenReturn("child");when(child.state()).thenReturn("NEEDS_INPUT");
        when(child.flowId()).thenReturn(base.flowId());when(child.candidates()).thenReturn(List.of(ready,blocked));when(child.questions()).thenReturn(List.of());
        when(cases.createDraft(any(),eq(base),eq("agent-workspace"))).thenReturn(child);
        when(cases.apply(eq("child"),any())).thenReturn(new CaseGenerationService.ApplyResult(base.flowId(),base.revision(),"hash",List.of(incoming),List.of()));
        var result=tools.execute(session,turn,task);
        assertTrue(result.done());assertFalse(result.needsInput());assertNotNull(result.draft());
        assertEquals(base.nodes(),result.draft().flow().nodes());assertEquals(base.testPoints().getFirst(),result.draft().flow().testPoints().getFirst());
        assertTrue(result.draft().flow().testPoints().contains(incoming));
        assertTrue(result.draft().plan().questions().stream().anyMatch(q->q.contains("环境")));
        assertTrue(result.draft().plan().questions().stream().anyMatch(q->q.contains("需要订单数据")));
        verify(cases).createDraft(argThat(r->r.probe().mode()==io.yuan.octopus.scenario.generation.GenerationModel.ProbeMode.OFF),eq(base),anyString());
        verifyNoInteractions(execution,runs,defaults,chains);
        task.childId="child";when(cases.get("child")).thenReturn(child);
        tools.execute(session,turn,task);
        verify(cases,times(1)).createDraft(any(),any(),anyString());
    }
    @Test void recoveredChildOnlyUpdatesAnUnchangedDraftAndKeepsItsSavedRevision() {
        var original=TestingFixtures.flow();var context=new Context(null,original.flowId(),1,null,null,"test",null);
        var s=new Session();s.context=context;
        var turn=new Turn();turn.id="old";turn.context=context;turn.state="NEEDS_INPUT";s.turns.add(turn);
        var task=new Task();task.id="fill";task.plan=new TaskPlan(Action.FILL_FLOW,"补全","目标");task.state="BLOCKED";task.childId="child";turn.tasks.add(task);
        var plan=new OrderedFlowPlanningService.Plan(original.name(),List.of(),List.of(),List.of("旧问题"));
        var saved=AgentWorkspaceTools.atRevision(original,1);
        s.draft=new OrderedFlowPlanningService.Candidate(saved,plan,"fixture",List.of(),"hash",List.of(),null);
        var child=new FlowChainService.View("child",1,FlowChainService.State.READY,original,original,"original","result","test","goal","fixture","now","now",null,List.of(),List.of(),null,List.of());
        when(chains.get("child")).thenReturn(child);
        var recovered=tools.recoveredChain(s);assertNotNull(recovered);
        var candidate=AgentWorkspaceTools.chainCandidate(s,child);
        assertEquals(1,candidate.flow().revision());assertTrue(candidate.plan().questions().isEmpty(),"Do not repeat stale planning questions");
        s.draft=new OrderedFlowPlanningService.Candidate(new TestingModel.Flow(saved.flowId(),1,"human edit",saved.initialContext(),saved.nodes(),saved.dependencies(),saved.stateModels(),saved.testPoints()),plan,"fixture",List.of(),"hash",List.of(),null);
        assertNull(tools.recoveredChain(s),"Late results must not replace edited drafts");
        s.draft=candidate;turn.state="RUNNING";assertNull(tools.recoveredChain(s));
    }
    @Test void resumingExistingRunReadsItsVerdictWithoutIssuingAnotherBusinessRequest() {
        var s=new Session();var t=new Turn();t.context=new Context(null,null,null,"scenario",null,"test",null);
        var task=new Task();task.id="stable-task";task.plan=new TaskPlan(Action.RUN_SCENARIO,"验证","用户目标");task.childId="stable-run";
        task.executionApproved=true;task.executionScenarioId="scenario";
        task.executionProfile=new TestingModel.ExecutionProfile(Map.of(),Map.of(),Map.of(),"test");
        var run=new BusinessTestRun();run.id="stable-run";run.scenarioId="scenario";run.state="COMPLETED";run.verdict="UNVERIFIED";
        when(runs.findById(run.id)).thenReturn(Optional.of(run));
        var result=tools.execute(s,t,task);
        assertTrue(result.done());assertEquals("stable-run",result.childId());assertTrue(result.summary().contains("UNVERIFIED"));
        verifyNoInteractions(execution);assertEquals("UNVERIFIED",((Map<?,?>)result.artifact().data()).get("verdict"));
    }
    @Test void selectingAnotherFlowCannotExecuteAnUnrelatedScenario() {
        var s=new Session();var t=new Turn();t.context=new Context(null,"other-flow",1,"scenario",null,"test",null);
        when(execution.load("scenario")).thenReturn(TestingFixtures.ir());
        assertThrows(IllegalArgumentException.class,()->tools.executionProfile(s,t));verifyNoInteractions(defaults);
    }
    @Test void unapprovedExecutionCannotReachRunnerEvenIfModelAsksForIt() {
        var s=new Session();var t=new Turn();t.context=new Context(null,null,null,"scenario",null,"test",null);
        var task=new Task();task.plan=new TaskPlan(Action.RUN_SCENARIO,"运行","模型计划");
        assertThrows(IllegalArgumentException.class,()->tools.execute(s,t,task));verifyNoInteractions(execution,runs);
    }
    private Turn repositoryTurn() {
        var turn=new Turn();turn.context=new Context(new RepositoryPlanningContext.Scope("repo:orders",List.of("orders"),"main","a".repeat(40)),null,null,null,null,"test",null);return turn;
    }
    private Task repositoryTask(String goal) {
        var task=new Task();task.id="agent-task";task.plan=new TaskPlan(Action.ANALYZE_REPOSITORY,goal,"用户目标");return task;
    }
    private RepositoryAnalysisService.View repositoryView(String state,String goal,String taskId) {
        var request=new RepositoryAnalysisService.Request("repo:orders","main","a".repeat(40),null,null,false,goal);
        return new RepositoryAnalysisService.View("scope",state,request,"model","2026-12-01T00:00:00Z","2026-12-01T00:00:00Z",null,List.of(),List.of(),null,null,taskId);
    }
    @Test void changedGoalReplansInsteadOfResumingFailedAnalysisWithOldGoal() {
        when(analysis.get(any())).thenReturn(repositoryView("FAILED","old goal","old-task"));
        when(analysis.start(any())).thenReturn(repositoryView("QUEUED","new goal","new-task"));
        var result=tools.execute(new Session(),repositoryTurn(),repositoryTask("new goal"));
        assertFalse(result.done());assertEquals("new-task",result.childId());
        verify(analysis).start(argThat(r->Boolean.TRUE.equals(r.restart()) && r.goal().equals("new goal")));
    }
    @Test void anotherActiveGoalCannotBeMistakenForTheRequestedAnalysis() {
        when(analysis.get(any())).thenReturn(repositoryView("ANALYZING","old goal","old-task"));
        assertThrows(IllegalArgumentException.class,()->tools.execute(new Session(),repositoryTurn(),repositoryTask("new goal")));
        verify(analysis,never()).start(any());
    }
    @Test void concurrentAnalysisStartCannotAttachAnotherGoalsTask() {
        when(analysis.start(any())).thenReturn(repositoryView("QUEUED","other goal","other-task"));
        assertThrows(IllegalArgumentException.class,()->tools.execute(new Session(),repositoryTurn(),repositoryTask("new goal")));
    }
    @Test void alreadyDelegatedAnalysisKeepsItsChildIdentityWithoutRestarting() {
        var task=repositoryTask("current goal");task.childId="original-task";
        when(analysis.task(task.childId)).thenReturn(new RepositoryAnalysisTasks.Detail(task.childId,true,repositoryView("ANALYZING","current goal",task.childId),false,null));
        var result=tools.execute(new Session(),repositoryTurn(),task);
        assertEquals(task.childId,result.childId());assertFalse(result.done());
        verify(analysis,never()).get(any());verify(analysis,never()).start(any());
    }
}
