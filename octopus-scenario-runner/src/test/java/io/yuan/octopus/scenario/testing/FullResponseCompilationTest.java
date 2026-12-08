package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FullResponseCompilationTest {
    String plan() {return """
        {"reads":[{"id":"task","kind":"SQL","connection":{"repositoryKey":"repo","modulePath":"module","connectionId":"sql"},
        "sql":{"table":"orders","columns":["id","status"],"count":false,"where":[{"column":"id","operator":"EQ","value":{"source":"context","value":"id"}}]},"redis":null}],
        "expected":{"$row":{"read":"task","fields":{"id":{"$column":"id"},"status":{"$column":"status"}}}},"arrays":[],"times":[],"timeoutMillis":1000}
        """;}
    Operation operation() {return new Operation("get","v1","shop","orders","GET","/orders/{id}",Map.of("path.id",new Port("path","id","integer",true,null)),Map.of(),
        Map.of("200",Map.of("type","object","properties",Map.of("id",Map.of("type","integer","nullable",true),"status",Map.of("type","string","nullable",true)))),List.of(),new Source("MANUAL","fixture","fixture"),List.of("http","json"),null);}
    ApiTestPlanningService.Item item(String p) {return new ApiTestPlanningService.Item("full","full response","NORMAL",List.of(),List.of(),List.of(),List.of("S1"),"API",List.of(),
        new CaseDesign(List.of(new CaseDesign.Call("get",operation().ref(),List.of(new CaseDesign.Input("path.id","context","\"id\"")),List.of(),200,
            List.of(new CaseDesign.Check("full",DatastoreChecks.RESPONSE,null,p)),List.of("S1")))));}
    @Test void fullResponseCompilesWithoutScalarOutputsAndCapturesTheCurrentCall() {
        var item=item(plan());var operations=Map.of(operation().ref(),operation());
        CaseDesign.validate(item.execution(),operations.keySet(),Set.of("S1"));
        assertNull(DatastoreResponseCoverage.contractLimits(item,operations,true));
        assertTrue(DatastoreResponseCoverage.inspect(item,operations,true).complete());
        var flow=DesignedCaseCompiler.materialize(item,operations,"scope",DatastoreDesignTest.context());String frozen=canonical(flow);
        var store=mock(BusinessKnowledgeStore.class);when(store.operation(operation().ref())).thenReturn(operation());
        when(store.flow(flow.flowId(),flow.revision())).thenReturn(new FlowRevision(flow,hash(flow),"CONFIRMED","fixture","now"));
        var registry=new CapabilityRegistry();var ir=new ScenarioPlanner(store,new IrValidator(registry)).generate(flow.flowId(),flow.revision(),flow.testPoints().getFirst().id(),List.of());
        assertTrue(ir.steps().getFirst().outputs().isEmpty());assertEquals(Set.of("id"),ir.initialContext().keySet());
        var compiled=new JmxCompiler(new IrValidator(registry),registry).compile(ir,new ExecutionProfile(Map.of("shop.orders",new Target("http://127.0.0.1:1")),Map.of("id",1),Map.of(),"test"));
        assertTrue(compiled.jmx().contains("ResponseVerificationRuntime"));assertTrue(compiled.jmx().contains("oct.httpResponse"));
        assertTrue(compiled.jmx().indexOf("step:get")<compiled.jmx().indexOf("verify:get:full"));assertEquals(frozen,canonical(flow));
    }
    @Test void returnedIdentityCannotFilterTheOracleAndComparedRequestIdentityIsAllowed() {
        var p=ResponseVerification.parse(plan());
        assertDoesNotThrow(()->DatastoreChecks.requestBindings(p,Map.of("path.id",new Binding("context","id"))));
        assertThrows(IllegalArgumentException.class,()->DatastoreChecks.requestBindings(p,Map.of("path.id",new Binding("context","api.id"))));
        assertThrows(IllegalArgumentException.class,()->DesignedCaseCompiler.materialize(item(plan().replace("\"value\":\"id\"","\"value\":\"api.id\"")),Map.of(operation().ref(),operation()),"scope",DatastoreDesignTest.context()));
    }
    @Test void fullPlanStillCannotOmitOrHardcodeBusinessFields() {
        var operations=Map.of(operation().ref(),operation());
        assertFalse(DatastoreResponseCoverage.inspect(item(plan().replace(",\"status\":{\"$column\":\"status\"}","")),operations,true).complete());
        assertFalse(DatastoreResponseCoverage.inspect(item(plan().replace("{\"$column\":\"status\"}","\"PAID\"")),operations,true).complete());
    }
}
