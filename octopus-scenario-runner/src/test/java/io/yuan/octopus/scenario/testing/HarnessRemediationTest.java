package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;

class HarnessRemediationTest {
    Operation operation() {
        var base=TestingFixtures.login();
        return new Operation(base.operationId(),base.revision(),base.system(),base.service(),"GET","/tasks/{taskId}",
                Map.of("path.taskId",new Port("path","taskId","integer",true,null)),Map.of(),Map.of("200",Map.of("type","object"),"404",Map.of("type","object")),base.implementations(),base.source(),base.requiresCapabilities(),null);
    }
    ApiTestPlanningService.Item item(String id,int status,int task) {
        var checks=List.of(new CaseDesign.Check("success","JSON_EQUALS","$.success",status==200?"true":"false"),new CaseDesign.Check("data","JSON_EQUALS","$.data","null"));
        return new ApiTestPlanningService.Item(id,id,status==200?"NORMAL":"ERROR",List.of("运行前核验 taskId 的存在条件"),List.of("查询任务"),List.of("返回约定分支"),List.of("S1"),"API",List.of(),
                new CaseDesign(List.of(new CaseDesign.Call("query",operation().ref(),List.of(new CaseDesign.Input("path.taskId","literal",String.valueOf(task))),List.of(),status,checks,List.of("S1")))));
    }
    @Test void normalAndAbsentTaskAreSeparateExecutionsWithPreservedNullAndSource() {
        var normal=DesignedCaseCompiler.materialize(item("normal",200,1),Map.of(operation().ref(),operation()),"scope");
        var absent=DesignedCaseCompiler.materialize(item("absent",404,9999),Map.of(operation().ref(),operation()),"scope");
        assertNotEquals(normal.flowId(),absent.flowId());
        for(var flow:List.of(normal,absent)) {
            assertEquals(1,OrderedFlows.prefix(flow,flow.testPoints().getFirst()).size());
            assertEquals(1,flow.nodes().size());CaseDesign.validateTrace(flow);
            var point=flow.testPoints().getFirst();assertTrue(point.generatedFrom().expectationSources().values().stream().allMatch(s->s.type().equals("CODE")));
            assertNull(point.assertions().get("query").getLast().expected());
            CaseDesign.validateTrace(read(canonical(flow),Flow.class));
        }
        assertEquals(404,absent.testPoints().getFirst().assertions().get("query").getFirst().expected());
    }
    @Test void summaryCompactionUsesOnlyRejectedCandidateAndReferenceIndex() {
        var candidate=Map.of("memory",Map.of("summary","important behavior"));
        var context=RepositoryAnalysisWorkflow.compactionContext(Map.of("stage","ANALYZE","repository",Map.of(),"sources",List.of("large source"),"toolHistory",List.of("irrelevant"),"candidateToCorrect",candidate,"allowedEvidenceIds",List.of("S1")));
        assertEquals("COMPACT",context.get("mode"));assertEquals(candidate,context.get("candidateToCorrect"));assertEquals(List.of("S1"),context.get("allowedEvidenceIds"));assertFalse(context.containsKey("sources"));assertFalse(context.containsKey("toolHistory"));assertEquals(List.of("DONE"),context.get("allowedActions"));
    }
    @Test void targetPreflightUsesExplicitRoutesWithoutNarrowingUnspecifiedGoals() {
        var operations=List.of(operation(),TestingFixtures.login());
        assertEquals(List.of(operation()),ApiDocumentationService.targetOperations(operations,"生成 GET "+operation().path()+" 的正常和异常用例"));
        assertEquals(operations,ApiDocumentationService.targetOperations(operations,"设计完整业务链路"));
        assertEquals(operations,ApiDocumentationService.targetOperations(operations,null));
    }
    @Test void typedGapsSeparateRuntimeAndOptionalConditionsWithoutStringEquality() {
        var legacy=item("normal",200,1);
        var typed=new ApiTestPlanningService.Item(legacy.id(),legacy.title(),legacy.category(),legacy.preconditions(),legacy.steps(),legacy.expected(),legacy.evidenceIds(),legacy.automation(),List.of("旧摘要"),legacy.execution(),List.of(new ApiTestPlanningService.Gap("PRE_EXECUTION","任务存在性"),new ApiTestPlanningService.Gap("OPTIONAL","额外文案")));
        assertTrue(typed.blockingGaps().isEmpty());assertTrue(typed.runtimeConditions().contains("任务存在性"));
    }
    @Test void changingOnlyStatusOrNullOrInputCannotPassSemanticGate() {
        var flow=DesignedCaseCompiler.materialize(item("absent",404,9999),Map.of(operation().ref(),operation()),"scope");
        var json=com.google.gson.JsonParser.parseString(canonical(flow)).getAsJsonObject();
        json.getAsJsonArray("testPoints").get(0).getAsJsonObject().getAsJsonObject("assertions").getAsJsonArray("query").get(0).getAsJsonObject().addProperty("expected",200);
        assertThrows(IllegalArgumentException.class,()->CaseDesign.validateTrace(read(json,Flow.class)));
        var point=flow.testPoints().getFirst();
        var changed=new TestPoint(point.id(),point.title(),point.covers(),point.assertions(),Map.of("query",Map.of("path.taskId",new Binding("literal",1))),null,null,null,point.generatedFrom());
        assertThrows(IllegalArgumentException.class,()->CaseDesign.validateTrace(flow.withCalls(flow.nodes(),List.of(changed))));
    }
    @Test void explicitNullSurvivesHttpAndPersistenceButMissingExpectedFails() throws Exception {
        String missing="{\"id\":\"data\",\"kind\":\"JSON_EQUALS\",\"path\":\"$.data\"}";
        String provided=missing.substring(0,missing.length()-1)+",\"expected\":null}";
        assertNull(read(provided,Assertion.class).expected());assertThrows(IllegalArgumentException.class,()->read(missing,Assertion.class));
        var http=new tools.jackson.databind.json.JsonMapper();
        assertNull(http.readValue(provided,Assertion.class).expected());assertThrows(tools.jackson.databind.DatabindException.class,()->http.readValue(missing,Assertion.class));
        assertThrows(IllegalArgumentException.class,()->CaseDesign.value(null));assertNull(CaseDesign.value("null"));
    }
    @Test void receivedHttpFailureIsCompleteEvenIfSuccessOnlyMarkerIsMissing() {
        var compilation=new Compilation("","hash",Map.of("step:normal","flow/normal#p","complete:normal","flow/normal#p","step:error","flow/error#p","complete:error","flow/error#p"),List.of());
        var samples=List.of(new JmeterProcessExecutor.Sample("step:normal",true,"200",1,""),new JmeterProcessExecutor.Sample("complete:normal",true,"200",1,""),new JmeterProcessExecutor.Sample("step:error",false,"404",1,"Business verification failed: status"));
        var result=JmeterProcessExecutor.report("COMPLETED",samples,compilation,null);
        assertEquals("FAIL",result.verdict());assertTrue(result.executionComplete());assertNull(result.error());assertFalse(result.gatePassed());
        assertTrue(result.calls().stream().allMatch(c->c.dispatch().equals("DISPATCHED") && c.response().equals("RECEIVED")));
        var incomplete=JmeterProcessExecutor.report("COMPLETED",samples.subList(0,2),compilation,null);
        assertFalse(incomplete.executionComplete());assertNotEquals("PASS",incomplete.verdict());
    }
    @Test void repairDiagnosticsDistinguishTruncationSyntaxAndSemanticAndSurviveResume() {
        var ledger=new ArrayList<ApiTestPlanningService.ReadEvent>();var context=new HashMap<String,Object>();
        var stage=new ModelStage("DESIGN",ledger);var truncated=new FlowModelClient.Response("{", "model","length",100,100);
        var error=assertThrows(FlowFailure.class,()->stage.parse(truncated,ApiTestPlanningService.Decision.class));
        assertTrue(stage.repair(truncated,ApiTestPlanningService.Decision.class,error,"SCHEMA",context));
        assertEquals("OUTPUT_TRUNCATED",((Map<?,?>)ledger.getFirst().result()).get("category"));
        assertTrue(((Map<?,?>)ledger.getFirst().result()).containsKey("rejectedOutput"));
        for(int i=1;i<ModelStage.TOTAL_FAILURES;i++)new ModelStage("DESIGN",ledger).repair(null,Object.class,new IllegalArgumentException("branch conflict"),"SEMANTIC",context);
        assertThrows(FlowFailure.class,()->new ModelStage("DESIGN",ledger).call(()->{fail("恢复不能重置任务累计预算");return null;}));
    }
    @Test void pendingSearchRetainsCursorAndClearsOnlyAfterLastPage() {
        var options=new io.yuan.octopus.infra.common.SourceExploration.Options("gateway",null,null,40,"Filter",false,true,"**/*.java",null,null,null);
        var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();reads.add(new ApiTestPlanningService.ReadEvent("SEARCH_TEXT",List.of("gateway"),0,options,Map.of("complete",false,"nextCursor","400","candidateFiles",741,"scannedFiles",400)));
        var gap=ExplorationAgenda.pending(reads).getFirst();assertEquals("400",gap.options().cursor());assertEquals(options.path(),gap.options().path());
        reads.add(new ApiTestPlanningService.ReadEvent("SEARCH_TEXT",List.of("gateway"),0,gap.options(),Map.of("complete",true)));
        assertTrue(ExplorationAgenda.pending(reads).isEmpty());
    }
}
