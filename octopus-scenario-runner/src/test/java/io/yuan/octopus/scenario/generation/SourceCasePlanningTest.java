package io.yuan.octopus.scenario.generation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static io.yuan.octopus.scenario.generation.GenerationModel.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import io.yuan.octopus.scenario.testing.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SourceCasePlanningTest {
    final Flow flow=GenerationFixtures.flow(false);
    final String commit="a".repeat(40);
    Map<String,Operation> operations() {
        var result=new LinkedHashMap<>(GenerationFixtures.operations());
        var op=GenerationFixtures.create();
        var responses=new LinkedHashMap<>(op.responseSchema());
        responses.put("400",Map.of("type","object","properties",Map.of("success",Map.of("type","boolean"),"code",Map.of("type","integer"))));
        result.put(op.ref(),new Operation(op.operationId(),op.revision(),op.system(),op.service(),op.method(),op.path(),op.inputs(),op.requestSchema(),responses,
                List.of(new Implementation(7,"main",commit,"Create.handle()")),op.source(),op.requiresCapabilities(),op.securityProfile()));
        return result;
    }
    CaseEvidenceService.Evidence evidence(String revision) {
        return new CaseEvidenceService.Evidence(List.of(new RepositoryCatalogClient.SourceEvidence("S1",7,revision,"Create.java",10,24,"METHOD","if (quantity == 0) return badRequest();",false)),List.of(),List.of());
    }
    ModelIntentSource.PlanIntent proposal(String category,int status,Map<String,Object> overrides,List<String> ids) {
        return new ModelIntentSource.PlanIntent(null,null,"源码用例",category,"create",overrides,Map.of(),Map.of(),status,
                List.of(new ModelIntentSource.ModelAssertion("JSON_EQUALS","$.code",status == 400 ? 400 : "INVALID")),null,"实现明确拒绝",ids,null);
    }
    ModelIntentSource.Context context(CaseEvidenceService.Evidence e) {
        return new ModelIntentSource.Context(flow,"hash",flow.testPoints().getFirst(),operations(),null,10,"正常与异常","fixture",Set.of(),null,e);
    }
    @Test void normalCasePreservesDownstreamAndOutputsWhileNegativeStopsAtFailure() {
        var normal=ModelIntentSource.toIntent(proposal("NORMAL",201,Map.of("quantity",3),List.of()),flow,flow.testPoints().getFirst(),flow.steps(),operations(),null);
        assertFalse(normal.variation().negative());assertNull(normal.endAtStepRef());assertTrue(normal.suppressedOutputCalls()==null || normal.suppressedOutputCalls().isEmpty());
        assertEquals(flow.testPoints().getFirst().covers(),normal.targetCallIds());
        assertTrue(normal.issues().stream().noneMatch(i->i.contains("4xx")));
        var negative=ModelIntentSource.toIntent(proposal("NEGATIVE",400,Map.of("quantity",0),List.of("S1")),flow,flow.testPoints().getFirst(),flow.steps(),operations(),null,evidence(commit));
        assertTrue(negative.variation().negative());assertEquals("s2",negative.endAtStepRef());assertEquals(List.of("create"),negative.suppressedOutputCalls());
    }
    @Test void sourceExpectedValuesAreCandidatesOnlyWhenTheirVersionedReferencesExist() {
        var intent=ModelIntentSource.toIntent(proposal("NEGATIVE",400,Map.of("quantity",0),List.of("S1")),flow,flow.testPoints().getFirst(),flow.steps(),operations(),null,evidence(commit));
        var checked=ModelIntentSource.checked(intent,context(evidence(commit)));
        assertTrue(checked.expectations().stream().anyMatch(e->e.sourceType()==SourceType.CODE));
        assertTrue(checked.expectations().stream().noneMatch(e->e.sourceType()==SourceType.MISSING));
        var stale=ModelIntentSource.checked(intent,context(evidence("b".repeat(40))));
        assertTrue(stale.expectations().stream().anyMatch(e->e.sourceType()==SourceType.MISSING));
        var missing=ModelIntentSource.checked(intent,context(CaseEvidenceService.Evidence.empty()));
        assertTrue(missing.expectations().stream().anyMatch(e->e.sourceType()==SourceType.MISSING));
    }
    @Test void modelReceivesBothCoverageClassesAndActualCodeEvidence() {
        var model=mock(FlowModelClient.class);
        when(model.casePlan(any(),any(),any())).thenReturn(new FlowModelClient.VersionedResponse("{\"intents\":[],\"questions\":[]}","fixture","v2"));
        new ModelIntentSource(model).plan(context(evidence(commit)));
        var sent=ArgumentCaptor.forClass(Map.class);verify(model).casePlan(any(),sent.capture(),any());
        assertTrue(((List<?>)sent.getValue().get("coverage")).containsAll(List.of("NORMAL","NEGATIVE")));
        assertEquals(evidence(commit).sources(),sent.getValue().get("sources"));
        assertEquals(List.of("S1"),sent.getValue().get("allowedEvidenceIds"));
    }
    @Test void sourceReferencesCannotBypassResponseValueTypes() {
        var source = new Expectation("create",new Assertion("wrong","JSON_EQUALS","$.note",true),SourceType.CODE,"source/S1",null,null);
        var intent=ModelIntentSource.toIntent(proposal("NORMAL",201,Map.of(),List.of("S1")),flow,flow.testPoints().getFirst(),flow.steps(),operations(),null)
                .withExpectations(List.of(new Expectation("create",new Assertion("status","STATUS_EQUALS",null,201),SourceType.CONTRACT,GenerationFixtures.create().ref()+"#response/201",null,null),source),List.of());
        var checked=PlanGuard.checkSources(intent,flow,operations(),null,evidence(commit).sources());
        assertEquals(SourceType.MISSING,checked.get(1).sourceType());
        assertTrue(checked.get(1).note().contains("类型"));
    }
    @Test void quotedBooleansAndNumbersDoNotBecomeExecutableSourceAssertions() {
        var p=proposal("NEGATIVE",400,Map.of("quantity",0),List.of("S1"));
        p=new ModelIntentSource.PlanIntent(p.intentId(),p.parentIntentId(),p.title(),p.category(),p.callId(),p.overrides(),p.data(),p.slots(),
                400,List.of(new ModelIntentSource.ModelAssertion("JSON_EQUALS","$.success","false"),new ModelIntentSource.ModelAssertion("JSON_EQUALS","$.code","400")),null,"invalid types",p.evidence(),null);
        var intent=ModelIntentSource.toIntent(p,flow,flow.testPoints().getFirst(),flow.steps(),operations(),null,evidence(commit));
        assertEquals(2,ModelIntentSource.checked(intent,context(evidence(commit))).expectations().stream()
                .filter(e->e.sourceType()==SourceType.MISSING && e.note().contains("类型")).count());
    }
    @Test void unpreparedFixturesRemainVisibleAndBlockMaterialization() {
        var p=proposal("NEGATIVE",400,Map.of("quantity",0),List.of("S1"));
        p=new ModelIntentSource.PlanIntent(p.intentId(),p.parentIntentId(),p.title(),p.category(),p.callId(),p.overrides(),p.data(),p.slots(),
                p.rejectionStatus(),p.assertions(),p.intentionallyViolatedRule(),p.rationale(),p.evidence(),p.preconditionNotes(),List.of("准备指定状态的真实订单"));
        var intent=ModelIntentSource.toIntent(p,flow,flow.testPoints().getFirst(),flow.steps(),operations(),null,evidence(commit));
        var draft=IntentMaterializer.materialize(intent,"hash","happy","task",1,"model",Map.of(),Set.of());
        assertTrue(draft.issues().contains("待补充：准备指定状态的真实订单"));
        var store=GenerationFixtures.store(flow);
        var checks=new StaticChecks(GenerationFixtures.planner(store),store);
        var result=checks.check(GenerationFixtures.confirmed(flow),draft.point(),draft.issues(),null);
        assertFalse(result.result().ok());
        assertNull(result.ir(),"Unprepared fixtures cannot enter probing even when other assertions compile");
    }
    @Test void integersThatWouldRoundInBrowserAreNotMaterialized() {
        var intent=ModelIntentSource.toIntent(proposal("BOUNDARY",400,Map.of("quantity",Long.MAX_VALUE),List.of("S1")),flow,flow.testPoints().getFirst(),flow.steps(),operations(),null);
        assertFalse(intent.variation().inputs().containsKey("quantity"));
        assertTrue(intent.issues().stream().anyMatch(x->x.contains("精确表示")));
    }
    @Test void positiveVariantReplacesBaselineExpectationForTheSameField() {
        var p=proposal("NORMAL",201,Map.of(),List.of("S1"));
        p=new ModelIntentSource.PlanIntent(p.intentId(),p.parentIntentId(),p.title(),p.category(),p.callId(),p.overrides(),p.data(),p.slots(),
                201,List.of(new ModelIntentSource.ModelAssertion("JSON_EQUALS","$.body.status","PENDING")),null,"variant",p.evidence(),null);
        var intent=ModelIntentSource.toIntent(p,flow,flow.testPoints().getFirst(),flow.steps(),operations(),null);
        var statuses=intent.expectations().stream().filter(e->"JSON_EQUALS".equals(e.assertion().kind()) && "$.status".equals(e.assertion().path())).toList();
        assertEquals(1,statuses.size());assertEquals("PENDING",statuses.getFirst().assertion().expected());
    }
}
