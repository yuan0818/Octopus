package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.PrecisionTestAssessmentTest.*;

class PrecisionTestWorkflowTest {
    final BusinessKnowledgeStore store=mock(BusinessKnowledgeStore.class);
    final ApiTestPlanningService planning=mock(ApiTestPlanningService.class);
    final DesignedCaseCompiler compiler=mock(DesignedCaseCompiler.class);
    final RepositoryCatalogClient catalog=mock(RepositoryCatalogClient.class);
    final ScenarioPlanner validator=mock(ScenarioPlanner.class);
    final ApiDocumentationService docs=mock(ApiDocumentationService.class);
    final PrecisionTestWorkflow workflow=new PrecisionTestWorkflow(store,planning,compiler,catalog,docs,validator,mock(ProjectContextService.class));
    final Session session=new Session();final Turn turn=new Turn();final Task fill=new Task();
    final CaseDesign intent=design("JSON_CONTAINS","$.data[*].projectId","8");
    PrecisionTestWorkflowTest() {
        session.id="session";turn.id="turn";turn.context=new Context(SCOPE,null,null,null,null,"test","model",null,BASE);
        turn.goal="验证变更";turn.skill=io.yuan.octopus.infra.common.BuiltinCapabilities.all().stream().filter(c->c.id().equals("REGRESSION")).findFirst().orElseThrow();
        var impactTask=new Task();impactTask.id="impact";impactTask.plan=new TaskPlan(Action.ANALYZE_IMPACT,"impact","impact");
        impactTask.regressionRequest=new RegressionBatchService.StartRequest(List.of(1L),"main",BASE,TARGET,"test",60L,Map.of(),Map.of(),"MANUAL",null,"idempotent",null);
        var coverageTask=new Task();coverageTask.id="coverage";coverageTask.plan=new TaskPlan(Action.ASSESS_TEST_COVERAGE,"coverage","coverage");
        fill.id="fill";fill.plan=new TaskPlan(Action.FILL_TEST_GAPS,"fill","fill");turn.tasks.addAll(List.of(impactTask,coverageTask,fill));session.turns.add(turn);
        var impact=new BusinessTestImpactBridge.Impact(Map.of("coverage","STATIC_GRAPH","changedFiles",List.of()),List.of(),List.of());
        var design=new ApiTestPlanningService.Result("DRAFT","ready",SCOPE,List.of(item(intent)),List.of(),List.of(),List.of());
        var report=PrecisionTestAssessment.evaluate(SCOPE,BASE,impact,design,List.of(),Map.of("query@v1",operation(TARGET)));
        session.artifacts.add(PrecisionTestWorkflow.output(impactTask,"IMPACT","impact",impact));
        session.artifacts.add(PrecisionTestWorkflow.output(coverageTask,"PRECISION_COVERAGE","coverage",report));
        var candidate=new OrderedFlowPlanningService.Candidate(flow(intent),new OrderedFlowPlanningService.Plan("test",List.of(),List.of(),List.of(),"ready"),"model",List.of("query@v1"),"hash",List.of(operation(TARGET)),null);
        when(compiler.compile(any(),any())).thenReturn(List.of(candidate));
        when(validator.inspect(any())).thenReturn(new ScenarioPlanner.Inspection(true,List.of()));when(store.saveImpact(any())).thenReturn("e".repeat(64));
    }
    @Test void missingCasesWaitForReviewAndResumeUsesSavedDraftWithoutRegenerating() {
        var first=workflow.fill(session,turn,fill);assertTrue(first.needsInput());assertTrue(first.done());assertEquals(1,first.drafts().size());
        session.artifacts.add(first.artifact());var generated=first.drafts().getFirst().flow();
        assertTrue(generated.flowId().startsWith("precision_"));
        var savedFlow=new Flow(generated.flowId(),2,generated.name(),generated.initialContext(),generated.nodes(),generated.dependencies(),generated.stateModels(),generated.testPoints(),generated.steps(),generated.cleanup());
        var accepted=new FlowRevision(savedFlow,hash(savedFlow),"CONFIRMED","reviewer","now");
        session.appliedCases.put(generated.flowId(),new FlowRevision(generated,hash(generated),"DRAFT",null,null));
        when(store.flows()).thenReturn(List.of(accepted));when(store.flow(savedFlow.flowId(),2)).thenReturn(accepted);
        var resumed=workflow.fill(session,turn,fill);assertFalse(resumed.needsInput());verify(compiler,times(1)).compile(any(),any());
        session.artifacts.removeIf(a->a.id().equals(fill.id));session.artifacts.add(resumed.artifact());
        var frozen=workflow.freeze(session,turn);assertEquals(1,frozen.impact().testPoints().size());assertEquals(2,frozen.impact().testPoints().getFirst().flowRevision());
        assertEquals(hash(savedFlow),frozen.flowHashes().get(savedFlow.flowId()+"@2"));assertFalse(frozen.incomplete());
        var requirements=read(frozen.assessment().get("requirements"),PrecisionTestAssessment.Requirement[].class);
        assertEquals("SUPPLEMENTED",requirements[0].state());assertTrue(requirements[0].matchedCases().getFirst().contains("@2#"));
        verifyNoInteractions(planning,catalog,docs);
    }
    @Test void acceptedDraftCannotWeakenTheOriginalPropertyOracle() {
        var original=flow(intent);var p=original.testPoints().getFirst();
        var weakened=new TestPoint(p.id(),p.title(),p.covers(),Map.of("list",List.of(new Assertion("status","STATUS_EQUALS",null,200))),p.inputOverrides(),null,p.endAtStepRef(),null,p.generatedFrom());
        assertThrows(IllegalArgumentException.class,()->PrecisionTestWorkflow.verifyAdoption(original,original.withCalls(original.nodes(),List.of(weakened))));
    }
    @Test void readOnlyAssessmentUsesBothFixedVersionsAndPersistsBaselineAcrossPause() {
        var task=turn.tasks.get(1);var impactTask=turn.tasks.getFirst();
        session.artifacts.removeIf(a->a.id().equals("coverage") || a.id().equals("impact"));
        var changed=new BusinessTestImpactBridge.Impact(Map.of("coverage","PARTIAL","changedFiles",List.of(Map.of("path","gateway/Filter.java","ranges",List.of(List.of(40,45)),"oldRanges",List.of(List.of(30,35))))),List.of(),List.of());
        session.artifacts.add(PrecisionTestWorkflow.output(impactTask,"IMPACT","impact",changed));
        var docTask=new Task();docTask.id="docs";docTask.plan=new TaskPlan(Action.GENERATE_API_DOCS,"docs","docs");turn.tasks.add(docTask);
        session.artifacts.add(PrecisionTestWorkflow.output(docTask,"API_DOCUMENTATION","docs",Map.of("state","READY")));
        when(catalog.explore(any(),eq("file"),any(),eq(RepositoryCatalogClient.FileRead.class))).thenAnswer(call->{var scope=(RepositoryPlanningContext.Scope)call.getArgument(0);return new RepositoryCatalogClient.FileRead(null,new RepositoryCatalogClient.SourceEvidence(scope.commitId(),1,scope.commitId(),"gateway/Filter.java",1,160,"SOURCE_LINES","source",false));});
        var paused=new ApiTestPlanningService.Result("PAUSED","checkpoint",SCOPE,List.of(),List.of(),List.of(),List.of());
        when(planning.generate(any(),any(),any(),any(),any(),any(),any())).thenReturn(paused);
        var first=workflow.assess(session,turn,task,a->{});assertFalse(first.done());session.artifacts.add(first.artifact());
        workflow.assess(session,turn,task,a->{});
        verify(catalog,times(2)).explore(any(),eq("file"),any(),eq(RepositoryCatalogClient.FileRead.class));
        verify(planning,times(2)).generate(eq(SCOPE),any(),eq("model"),any(),argThat(c->c.get("baselineComparison") instanceof List<?> list && !list.isEmpty()),any(),any());
        verifyNoInteractions(compiler);
    }
}
