package io.yuan.octopus.scenario.testing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import io.yuan.octopus.scenario.generation.CaseGenerationService;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CaseLibraryTest {
    TestPoint point(String id,int code,String key) {
        return new TestPoint(id,"检查返回码",List.of("get"),Map.of("get",List.of(new Assertion("status","STATUS_EQUALS",null,200),new Assertion("code","JSON_EQUALS","$.body.code",code))),Map.of(),null,null,null,
                key==null?null:new CaseGeneration("source","MODEL","fingerprint-"+code,"normal","task","intent",1,null,null,null,"NORMAL",key,"已准备数据"));
    }
    Flow flow(int revision,List<TestPoint> points) {
        var call=new FlowNode("get","GET /tasks","tasks@v1",Map.of(),List.of(),List.of(),0);
        return new Flow("flow",revision,"任务查询",Map.of(),null,List.of(),List.of(),points,List.of(new FlowStep("s1","查询","SERIAL",List.of(call))),null);
    }
    FlowRevision revision(Flow f,String state){return new FlowRevision(f,hash(f),state,"reviewer","now");}
    @Test void duplicateBehaviorIgnoresAssertionIdsAndNumericRepresentation() {
        var p=point("first",200,null);
        var other=new TestPoint("new","不同标题",p.covers(),Map.of("get",List.of(new Assertion("s2","STATUS_EQUALS",null,200.0),new Assertion("c2","JSON_EQUALS","$.body.code",200.0))),Map.of(),null);
        assertEquals("DUPLICATE",CaseLibraryPolicy.match(flow(1,List.of(p)),other).action());
    }
    @Test void realBodyFieldsAreNotDeduplicatedWithRootPaths() {
        for(String suffix:List.of("",".code","[0]")) {
            var nested=new TestPoint("nested","body 字段",List.of("get"),Map.of("get",List.of(new Assertion("value","JSON_EQUALS","$.body"+suffix,1))),Map.of(),null);
            var root=new TestPoint("root","根字段",List.of("get"),Map.of("get",List.of(new Assertion("value","JSON_EQUALS","$"+suffix,1))),Map.of(),null);
            assertNotEquals(CaseLibraryPolicy.contentHash(nested),CaseLibraryPolicy.contentHash(root));
            assertEquals("NEW",CaseLibraryPolicy.match(flow(1,List.of(nested)),root).action());
        }
    }
    @Test void changedOracleUsesStableConditionKeyButDifferentConditionsStaySeparate() {
        var f=flow(1,List.of(point("original",200,"same-condition")));
        assertEquals(new CaseLibraryPolicy.Match("UPDATE","original","检查返回码"),CaseLibraryPolicy.match(f,point("new",201,"same-condition")));
        assertEquals("NEW",CaseLibraryPolicy.match(f,point("another",201,"other-condition")).action());
    }
    @Test void stableCaseKeyDistinguishesInputConditionsAndIgnoresOracleEdits() {
        var a=intent(1,200);var renamed=intent(1,201);var other=intent(2,200);
        assertEquals(io.yuan.octopus.scenario.generation.IntentMaterializer.caseKey(a,"normal"),io.yuan.octopus.scenario.generation.IntentMaterializer.caseKey(renamed,"normal"));
        assertNotEquals(io.yuan.octopus.scenario.generation.IntentMaterializer.caseKey(a,"normal"),io.yuan.octopus.scenario.generation.IntentMaterializer.caseKey(other,"normal"));
    }
    io.yuan.octopus.scenario.generation.GenerationModel.TestIntent intent(int input,int code) {
        return new io.yuan.octopus.scenario.generation.GenerationModel.TestIntent("intent",null,io.yuan.octopus.scenario.generation.GenerationModel.Strategy.MODEL,"rule","case","NORMAL",List.of("get"),null,null,null,null,
            List.of(new io.yuan.octopus.scenario.generation.GenerationModel.Expectation("get",new Assertion("code","JSON_EQUALS","$.code",code),io.yuan.octopus.scenario.generation.GenerationModel.SourceType.CONTRACT,"contract",null,null)),
            Map.of("get",Map.of("query.page",new Binding("literal",input))),Map.of(),null,null,List.of());
    }
    @Test void newOptionalMetadataDoesNotChangeOldCanonicalPayloads() {
        String json=canonical(new CaseGeneration("h","r","f","p"));
        assertEquals("{\"fingerprint\":\"f\",\"flowHash\":\"h\",\"sourcePointId\":\"p\",\"sourceRule\":\"r\"}",json);
        var generated=point("p",200,"key");assertEquals(canonical(generated),canonical(read(canonical(generated),TestPoint.class)));
        assertEquals("{\"number\":2E+2}",canonical(Map.of("number",200.0)),"Existing persisted hashes retain their numeric encoding");
    }
    record Fixture(BusinessKnowledgeStore store,BusinessTestScenarioRepository scenarios,BusinessTestRunRepository runs,CaseGenerationService generation,CaseLibraryService service,AtomicReference<FlowRevision> current) {}
    Fixture fixture(TestPoint candidate) {
        var store=mock(BusinessKnowledgeStore.class);var scenarios=mock(BusinessTestScenarioRepository.class);var runs=mock(BusinessTestRunRepository.class);var generation=mock(CaseGenerationService.class);var planner=mock(ScenarioPlanner.class);
        var original=revision(flow(1,List.of(point("original",200,"same-condition"))),"CONFIRMED");var current=new AtomicReference<>(original);
        when(store.flows()).thenAnswer(i->current.get()==original?List.of(original):List.of(current.get(),original));when(store.flow("flow",1)).thenReturn(original);
        when(store.saveDraft(any())).thenAnswer(i->{Flow input=i.getArgument(0);assertEquals(current.get().definition().revision(),input.revision());var saved=revision(flow(input.revision()+1,input.testPoints()),"DRAFT");current.set(saved);return saved;});
        var task=mock(CaseGenerationService.TaskView.class);when(task.flowId()).thenReturn("flow");when(task.flowRevision()).thenReturn(1);
        var view=mock(CaseGenerationService.CandidateView.class);when(view.intentId()).thenReturn("intent");when(view.status()).thenReturn("READY_FOR_REVIEW");when(view.point()).thenReturn(candidate);
        when(task.candidates()).thenReturn(List.of(view));when(generation.get("task")).thenReturn(task);when(generation.sourceFlow("task")).thenReturn(original.definition());
        when(generation.intent("task","intent")).thenReturn(new CaseGenerationService.IntentDetail(null,List.of(),List.of()));
        when(generation.apply(eq("task"),any())).thenReturn(new CaseGenerationService.ApplyResult("flow",1,original.hash(),List.of(candidate),List.of()));
        when(scenarios.findTop500ByFlowIdAndTestPointIdOrderByCreatedAtDesc(anyString(),anyString())).thenReturn(List.of());
        var op=new Operation("tasks","v1","Octopus","api","GET","/tasks",Map.of(),Map.of(),Map.of(),List.of(),new Source("MANUAL","test","digest"),List.of("http"),null);when(store.operations()).thenReturn(List.of(op));
        return new Fixture(store,scenarios,runs,generation,new CaseLibraryService(store,scenarios,runs,generation,planner),current);
    }
    @Test void adoptionPersistsNewRevisionAndRetryDoesNotCreateDuplicates() {
        var f=fixture(point("new",201,"same-condition"));var before=f.current.get();
        var adopted=f.service.adopt("task",new CaseLibraryService.Adopt(1,before.hash(),List.of("intent"),Map.of()));
        assertEquals(1,adopted.updated());assertEquals(0,adopted.added());assertEquals(2,adopted.flow().definition().revision());assertEquals("DRAFT",adopted.flow().status());
        assertEquals("original",adopted.pointIds().getFirst());assertEquals(200,before.definition().testPoints().getFirst().assertions().get("get").get(1).expected());
        var retry=f.service.adopt("task",new CaseLibraryService.Adopt(2,adopted.flow().hash(),List.of("intent"),Map.of()));
        assertEquals(1,retry.skipped());verify(f.store,times(1)).saveDraft(any());
        assertEquals(1,f.service.list("","Octopus","GET /tasks","NORMAL","DRAFT",1,20).total());
    }
    @Test void adoptionFromUnsavedSnapshotComparesTheFrozenTemplateWithoutLookingUpItsRevision() {
        var f=fixture(point("new",201,"same-condition"));var target=f.current.get();
        when(f.generation.sourceFlow("task")).thenReturn(flow(0,target.definition().testPoints()));
        when(f.generation.get("task").flowRevision()).thenReturn(0);
        assertTrue(f.service.preview("task").compatible());
        var adopted=f.service.adopt("task",new CaseLibraryService.Adopt(target.definition().revision(),target.hash(),List.of("intent"),Map.of()));
        assertEquals("DRAFT",adopted.flow().status());assertEquals(1,adopted.updated());
        verify(f.store,never()).flow(anyString(),anyInt());
    }
    @Test void changingOnlyTheJsonPathUpdatesTheStoredOracle() {
        var p=point("candidate",200,"same-condition");
        var candidate=new TestPoint(p.id(),p.title(),p.covers(),Map.of("get",List.of(new Assertion("status","STATUS_EQUALS",null,200),
                new Assertion("code","JSON_EQUALS","$.code",200))),p.inputOverrides(),null,null,null,p.generatedFrom());
        var f=fixture(candidate);var before=f.current.get();
        var adopted=f.service.adopt("task",new CaseLibraryService.Adopt(1,before.hash(),List.of("intent"),Map.of()));
        assertEquals(1,adopted.updated());assertEquals(0,adopted.skipped());
        assertEquals("$.code",adopted.flow().definition().testPoints().getFirst().assertions().get("get").get(1).path());
        assertEquals("$.body.code",before.definition().testPoints().getFirst().assertions().get("get").get(1).path());
    }
    @Test void stalePreviewAndUnresolvedCandidatesCannotBeAdopted() {
        var f=fixture(point("new",201,"other"));
        assertThrows(RunSubmissionStore.Conflict.class,()->f.service.adopt("task",new CaseLibraryService.Adopt(1,"stale",List.of("intent"),Map.of())));
        when(f.generation.get("task").candidates().getFirst().status()).thenReturn("BLOCKED");
        assertThrows(IllegalArgumentException.class,()->f.service.adopt("task",new CaseLibraryService.Adopt(1,f.current.get().hash(),List.of("intent"),Map.of())));
        verify(f.store,never()).saveDraft(any());
    }
    @Test void latestResultRetainsTheExecutedRevisionAndHistoryRetainsOldOracle() {
        var f=fixture(point("new",201,"same-condition"));var old=f.current.get();f.service.adopt("task",new CaseLibraryService.Adopt(1,old.hash(),List.of("intent"),Map.of()));
        var scenario=new BusinessTestScenario();scenario.id="snapshot";scenario.flowId="flow";scenario.testPointId="original";scenario.flowRevision=1;scenario.irHash="immutable";scenario.createdAt=Instant.now();
        var run=new BusinessTestRun();run.id="run";run.scenarioId=scenario.id;run.state="COMPLETED";run.verdict="PASS";run.createdAt=Instant.now();
        when(f.scenarios.findTop500ByFlowIdAndTestPointIdOrderByCreatedAtDesc("flow","original")).thenReturn(List.of(scenario));when(f.runs.findTop200ByScenarioIdInOrderByCreatedAtDesc(any())).thenReturn(List.of(run));
        var row=f.service.list("任务","","","","",1,20).items().getFirst();assertEquals(2,row.flowRevision());assertEquals(1,row.latestRun().flowRevision());
        assertFalse(row.hasExecutionVersion(),"An old snapshot is not a runnable version of the current case");
        var currentSnapshot=new BusinessTestScenario();currentSnapshot.id="current-snapshot";currentSnapshot.flowRevision=2;
        when(f.scenarios.findTop500ByFlowIdAndTestPointIdOrderByCreatedAtDesc("flow","original")).thenReturn(List.of(currentSnapshot,scenario));
        assertTrue(f.service.list("任务","","","","",1,20).items().getFirst().hasExecutionVersion());
        when(f.scenarios.findTop500ByFlowIdAndTestPointIdOrderByCreatedAtDesc("flow","original")).thenReturn(List.of(scenario));
        var history=f.service.detail("flow","original",1);assertEquals(200,history.point().assertions().get("get").get(1).expected());assertEquals(2,history.versions().size());assertEquals("immutable",history.executions().getFirst().irHash());
    }
    @Test void summaryUsesExecutedPrefixAndEffectiveInputsWithoutExposingValues() {
        var f=fixture(point("candidate",200,null));
        var first=new FlowNode("first","第一次查询","tasks@v1",Map.of("query.name",new Binding("environment","default.name")),List.of(),List.of(),0);
        var second=new FlowNode("second","第二次查询","tasks@v1",Map.of("query.name",new Binding("environment",Map.of("key","case.name"))),List.of(),List.of(),0);
        var later=new FlowNode("later","后续查询","tasks@v1",Map.of("query.name",new Binding("environment","later.name")),List.of(),List.of(),0);
        var assertions=Map.of("first",List.of(new Assertion("ok","STATUS_EQUALS",null,200)),
                "second",List.of(new Assertion("bad","STATUS_EQUALS",null,400),new Assertion("reason","JSON_EXISTS","$.message",null)),
                "later",List.of(new Assertion("later-ok","STATUS_EQUALS",null,201)));
        var overrides=Map.of("first",Map.of("query.name",new Binding("literal","do-not-expose-value")));
        var negative=new TestPoint("negative","中止于异常步骤",List.of("first","second"),assertions,overrides,null,"s1");
        var full=new TestPoint("full","完整流程",List.of("first","second","later"),assertions,overrides,null);
        var steps=List.of(new FlowStep("s1","重复查询","SERIAL",List.of(first,second),List.of(new GroupAssertion("same","first.id","second.id"))),
                new FlowStep("s2","后续查询","SERIAL",List.of(later)));
        f.current.set(revision(new Flow("flow",2,"测试摘要",Map.of(),null,List.of(),List.of(),List.of(negative,full),steps),"CONFIRMED"));
        var rows=f.service.list("","","","","",1,20).items();
        var row=rows.stream().filter(e->e.pointId().equals("negative")).findFirst().orElseThrow();
        assertEquals(List.of("GET /tasks"),row.apis());
        assertEquals(new CaseLibraryService.CaseSummary(1,2,4,List.of(200,400),List.of("CALL_COMPARE","JSON_EXISTS"),List.of("case.name"),"执行至第 1 步"),row.summary());
        var fullSummary=rows.stream().filter(e->e.pointId().equals("full")).findFirst().orElseThrow().summary();
        assertEquals(2,fullSummary.stepCount());assertEquals(3,fullSummary.callCount());assertEquals(5,fullSummary.assertionCount());
        assertEquals(List.of("case.name","later.name"),fullSummary.environmentKeys());assertEquals("完整流程",fullSummary.scope());
    }
    @Test void adoptedCasePersistsAcrossStoreReloadWithoutChangingConfirmedHistory() {
        try(var neo4j=org.neo4j.harness.Neo4jBuilders.newInProcessBuilder().withDisabledServer().build();
            var driver=org.neo4j.driver.GraphDatabase.driver(neo4j.boltURI(),org.neo4j.driver.AuthTokens.none())) {
            var store=new BusinessKnowledgeStore(driver);var mocks=fixture(point("new",201,"same-condition"));
            store.saveOperation(mocks.store.operations().getFirst());
            var original=store.saveDraft(flow(0,List.of(point("original",200,"same-condition"))));
            store.decide("flow",1,original.hash(),"fixture-reviewer",true);
            var planner=new ScenarioPlanner(store,new IrValidator(new CapabilityRegistry()));
            var service=new CaseLibraryService(store,mocks.scenarios,mocks.runs,mocks.generation,planner);
            var result=service.adopt("task",new CaseLibraryService.Adopt(1,original.hash(),List.of("intent"),Map.of()));
            assertEquals(2,result.flow().definition().revision());
            var reopened=new BusinessKnowledgeStore(driver);
            assertEquals("CONFIRMED",reopened.flow("flow",1).status());
            assertEquals(original.hash(),reopened.flow("flow",1).hash());
            assertEquals("DRAFT",reopened.flow("flow",2).status());
            var persisted=reopened.flow("flow",2).definition().testPoints().getFirst();
            assertEquals("original",persisted.id());assertEquals("same-condition",persisted.generatedFrom().caseKey());
            assertEquals(201,((Number)persisted.assertions().get("get").get(1).expected()).intValue());
            assertEquals(1,service.adopt("task",new CaseLibraryService.Adopt(2,result.flow().hash(),List.of("intent"),Map.of())).skipped());
            assertEquals(2,reopened.flows().size());
        }
    }
    @Test void changingFlowStepsInvalidatesOldSuggestions() {
        var f=fixture(point("new",201,"other"));var old=f.current.get().definition();
        var changed=new Flow(old.flowId(),2,old.name(),Map.of("required",new Variable("string",false)),old.nodes(),old.dependencies(),old.stateModels(),old.testPoints(),old.steps(),old.cleanup());f.current.set(revision(changed,"DRAFT"));
        assertFalse(f.service.preview("task").compatible());
        assertThrows(IllegalArgumentException.class,()->f.service.adopt("task",new CaseLibraryService.Adopt(2,f.current.get().hash(),List.of("intent"),Map.of())));
    }
}
