package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import io.yuan.octopus.scenario.generation.CaseGenerationService;

class AgentWorkspaceToolsTest {
    @Test void repositoryOnlyGenerationUsesSourcePlanningWithoutExecutionOrSavedFlow() {
        tools.apiTestPlanning=mock(ApiTestPlanningService.class);
        var turn=repositoryTurn();turn.goal="/api/analysis/local 生成测试项";turn.documents=List.of();
        when(tools.apiTestPlanning.generate(any(),anyString(),any(),anyList(),anyMap(),any(),any())).thenReturn(new ApiTestPlanningService.Result("DRAFT","已取证",turn.context.repository(),
                List.of(new ApiTestPlanningService.Item("T1","提交","NORMAL",List.of(),List.of("提交"),List.of("创建任务"),List.of("source"),"API",List.of())),List.of(),List.of(),List.of()));
        var task=new Task();task.id="test";task.plan=new TaskPlan(Action.GENERATE_CASES,"生成测试项","目标");
        var result=tools.execute(new Session(),turn,task);
        assertEquals("CASES",result.artifact().kind());assertFalse(result.needsInput());assertTrue(result.done());
        verifyNoInteractions(execution,runs,defaults);
    }
    final BusinessTestExecutionService execution=mock(BusinessTestExecutionService.class);
    final BusinessTestRunRepository runs=mock(BusinessTestRunRepository.class);
    final ExecutionDefaultsService defaults=mock(ExecutionDefaultsService.class);
    final RepositoryAnalysisService analysis=mock(RepositoryAnalysisService.class);
    final FlowChainService chains=mock(FlowChainService.class);
    final AgentWorkspaceTools tools=new AgentWorkspaceTools(mock(BusinessKnowledgeStore.class),mock(OrderedFlowPlanningService.class),
            chains,mock(ScenarioPlanner.class),execution,defaults,runs,mock(RunTriageService.class),
            analysis,mock(RepositoryKnowledgeChat.class),mock(RepositoryCatalogClient.class),mock(CaseGenerationService.class),mock(AgentRegressionWorkflow.class));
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
