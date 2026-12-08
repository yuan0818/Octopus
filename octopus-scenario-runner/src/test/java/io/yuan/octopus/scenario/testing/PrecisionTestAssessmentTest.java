package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;

class PrecisionTestAssessmentTest {
    static final String BASE="a".repeat(40),TARGET="b".repeat(40);
    static final RepositoryPlanningContext.Scope SCOPE=new RepositoryPlanningContext.Scope("repo",List.of(),"main",TARGET);
    static Operation operation(String commit) {
        return new Operation("query","v1","Octopus","api","GET","/items",Map.of("query.active",new Port("query","active","boolean",true,null)),Map.of(),
                Map.of("200",Map.of("type","object","properties",Map.of("data",Map.of("type","array","items",Map.of("type","object","properties",Map.of("projectId",Map.of("type","integer"),"otherId",Map.of("type","integer"))))))),
                List.of(new Implementation(1,"main",commit,"Query.list()")),new Source("CODE","Query.java","digest"),List.of("http","json"),null);
    }
    static CaseDesign design(String kind,String path,String expected) {
        return new CaseDesign(List.of(new CaseDesign.Call("list","query@v1",List.of(new CaseDesign.Input("query.active","literal","true")),List.of(),200,
                List.of(new CaseDesign.Check("property",kind,path,expected)),List.of("source"))));
    }
    static ApiTestPlanningService.Item item(CaseDesign design) {
        return new ApiTestPlanningService.Item("T1","project property","NORMAL",List.of(),List.of("list items"),List.of("project matches"),List.of("source"),"API",List.of(),design);
    }
    static Flow flow(CaseDesign design) {return DesignedCaseCompiler.materialize(item(design),Map.of("query@v1",operation(TARGET)),"scope");}
    boolean covers(Flow f,CaseDesign design,Operation op) {return PrecisionTestAssessment.covers(f,f.testPoints().getFirst(),design,Map.of(op.ref(),op),SCOPE);}

    @Test void callingTheApiOrCheckingStatusOrContainerIsNotBusinessCoverage() {
        var expected=design("JSON_CONTAINS","$.body.data[*].projectId","8");var f=flow(expected);var p=f.testPoints().getFirst();
        var statusOnly=new TestPoint(p.id(),p.title(),p.covers(),Map.of("list",List.of(new Assertion("status","STATUS_EQUALS",null,200))),Map.of(),null);
        assertFalse(covers(f.withCalls(f.nodes(),List.of(statusOnly)),expected,operation(TARGET)));
        assertFalse(covers(flow(design("JSON_EXISTS","$.data","null")),design("JSON_EXISTS","$.data","null"),operation(TARGET)));
    }
    @Test void valuesUnderAnotherPropertyDoNotSatisfyTheRequirement() {
        var expected=design("JSON_CONTAINS","$.body.data[*].projectId","8");
        assertFalse(covers(flow(design("JSON_CONTAINS","$.data[*].otherId","8")),expected,operation(TARGET)));
        assertTrue(covers(flow(design("JSON_CONTAINS","$.data[*].projectId","8")),expected,operation(TARGET)));
    }
    @Test void inputConditionsResponseBranchAndSourceVersionMustMatch() {
        var expected=design("JSON_CONTAINS","$.data[*].projectId","8");var f=flow(expected);var p=f.testPoints().getFirst();
        var differentInput=new TestPoint(p.id(),p.title(),p.covers(),p.assertions(),Map.of("list",Map.of("query.active",new Binding("literal",false))),null);
        assertFalse(covers(f.withCalls(f.nodes(),List.of(differentInput)),expected,operation(TARGET)));
        var differentStatus=new TestPoint(p.id(),p.title(),p.covers(),Map.of("list",List.of(new Assertion("status","STATUS_EQUALS",null,404),new Assertion("property","JSON_CONTAINS","$.data[*].projectId",8))),Map.of(),null);
        assertFalse(covers(f.withCalls(f.nodes(),List.of(differentStatus)),expected,operation(TARGET)));
        assertFalse(covers(f,expected,operation(BASE)));
    }
    @Test void legacyMembershipFieldNormalizesToTheSameSpecificProperty() {
        var expected=design("JSON_CONTAINS_CONTEXT","$.data[*].projectId","{\"key\":\"projectId\",\"type\":\"integer\"}");
        var f=flow(expected);var p=f.testPoints().getFirst();
        var legacy=new TestPoint(p.id(),p.title(),p.covers(),Map.of("list",List.of(new Assertion("status","STATUS_EQUALS",null,200),new Assertion("legacy","JSON_CONTAINS_CONTEXT","$.body.data",Map.of("key","projectId","type","integer","field","projectId")))),Map.of(),null);
        assertTrue(covers(f.withCalls(f.nodes(),List.of(legacy)),expected,operation(TARGET)));
    }
    @Test void impactAssociationWithoutPropertyMatchStaysAGapAndUnrelatedCasesAreExplained() {
        var expected=design("JSON_CONTAINS","$.data[*].projectId","8");var wrong=flow(design("JSON_CONTAINS","$.data[*].otherId","8"));
        var revision=new FlowRevision(wrong,hash(wrong),"CONFIRMED","qa","now");
        var impact=new BusinessTestImpactBridge.Impact(Map.of("coverage","STATIC_GRAPH","changedFiles",List.of(Map.of("path","Gateway.java"))),List.of(),List.of());
        var design=new ApiTestPlanningService.Result("DRAFT","ready",SCOPE,List.of(item(expected)),List.of(),List.of(new RepositoryCatalogClient.SourceEvidence("source",1,TARGET,"Gateway.java",1,20,"FILE","source",false)),List.of());
        var report=PrecisionTestAssessment.evaluate(SCOPE,BASE,impact,design,List.of(revision),Map.of("query@v1",operation(TARGET)));
        assertEquals("GAP",report.requirements().getFirst().state());assertFalse(report.decisions().getFirst().selected());assertFalse(report.decisions().getFirst().reason().isBlank());
        assertEquals("SOURCE_DESIGN",report.changes().getFirst().state());
        var missing=new BusinessTestImpactBridge.Impact(Map.of("coverage","PARTIAL","changedFiles",List.of(Map.of("path","filters/Policy.yaml"))),List.of(),List.of());
        assertEquals("UNASSESSED",PrecisionTestAssessment.evaluate(SCOPE,BASE,missing,design,List.of(revision),Map.of("query@v1",operation(TARGET))).changes().getFirst().state());
    }

    @Test void compatibleOldCaseCanBeReusedWithoutChangingItsVersionOrOracles() {
        var expected=design("JSON_CONTAINS","$.data[*].projectId","8");var f=flow(expected);var target=operation(TARGET);
        var old=new Operation("query","old",target.system(),target.service(),target.method(),target.path(),target.inputs(),target.requestSchema(),target.responseSchema(),List.of(new Implementation(1,"main",BASE,"Query.list()")),target.source(),target.requiresCapabilities(),null);
        var node=f.nodes().getFirst();var oldCall=new FlowNode(node.id(),node.label(),old.ref(),node.inputs(),node.outputs(),node.states(),0);
        var existing=f.withCalls(List.of(oldCall),f.testPoints());
        assertTrue(PrecisionTestAssessment.covers(existing,existing.testPoints().getFirst(),expected,Map.of(old.ref(),old,target.ref(),target),SCOPE));
        var changed=new Operation(target.operationId(),target.revision(),target.system(),target.service(),target.method(),target.path(),target.inputs(),target.requestSchema(),Map.of("200",Map.of("type","string")),target.implementations(),target.source(),target.requiresCapabilities(),null);
        assertFalse(PrecisionTestAssessment.covers(existing,existing.testPoints().getFirst(),expected,Map.of(old.ref(),old,changed.ref(),changed),SCOPE));
    }
}
