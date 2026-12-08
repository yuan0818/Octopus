package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;

class DatastoreResponseTest {
    VerificationPlan plan() {
        var original=DatastoreDesignTest.plan("SQL","order.id");
        return new VerificationPlan(original.kind(),original.connection(),"本次 API 状态与 DB 一致",original.sql(),null,null,
                new VerificationPlan.Expectation("$.rows[0].status","EQ",new VerificationPlan.Value("response","api.status")),1000);
    }
    @Test void responseMustBeCurrentNonSensitiveOutputNotEnvironmentOrUpstream() {
        var variables=Map.of("order.id",new Variable("string",false),"api.status",new Variable("string",false));
        assertDoesNotThrow(()->DatastoreChecks.bindings(plan(),"current",variables,Map.of("order.id","current","api.status","current"),new HashSet<>()));
        assertThrows(IllegalArgumentException.class,()->DatastoreChecks.bindings(plan(),"current",variables,Map.of(),new HashSet<>()));
        assertThrows(IllegalArgumentException.class,()->DatastoreChecks.bindings(plan(),"current",variables,Map.of("api.status","upstream"),new HashSet<>()));
        assertThrows(IllegalArgumentException.class,()->DatastoreChecks.responseBindings(plan(),List.of(new Output("api.status","$.status","string",true))));
        assertThrows(IllegalArgumentException.class,()->DatastoreChecks.responseBindings(plan(),List.of(new Output("api.status","$.status","object",false))));
    }
    @Test void identityMustBeLinkedToTheCurrentRequestOrResponse() {
        var output=List.of(new Output("api.status","$.status","string",false));
        assertThrows(IllegalArgumentException.class,()->DatastoreChecks.entityBindings(plan(),Map.of("path.id",new Binding("context","other.id")),output));
        assertDoesNotThrow(()->DatastoreChecks.entityBindings(plan(),Map.of("path.id",new Binding("context","order.id")),output));
        assertDoesNotThrow(()->DatastoreChecks.entityBindings(plan(),Map.of(),List.of(new Output("order.id","$.id","string",false))));
    }
    @Test void designCompilationCannotTreatAnEnvironmentValueAsCurrentResponse() {
        var item=DatastoreDesignTest.item(List.of(plan()));
        var variables=new HashMap<>(DatastoreDesignTest.context().variables());variables.put("api.status",new Variable("string",false));
        var context=new DatastoreDesign.Context(DatastoreDesignTest.context().connections(),variables);
        assertThrows(IllegalArgumentException.class,()->DesignedCaseCompiler.materialize(item,Map.of(DatastoreDesignTest.operation().ref(),DatastoreDesignTest.operation()),"scope",context));
        var call=item.execution().calls().getFirst();
        var outputs=new ArrayList<>(call.outputs());outputs.add(new Output("api.status","$.status","string",false));
        var next=new CaseDesign.Call(call.id(),call.operationRef(),call.inputs(),outputs,call.expectedStatus(),call.checks(),call.evidenceIds());
        var changed=new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),new CaseDesign(List.of(next)));
        var flow=DesignedCaseCompiler.materialize(changed,Map.of(DatastoreDesignTest.operation().ref(),DatastoreDesignTest.operation()),"scope",DatastoreDesignTest.context());
        var ir=DatastoreDesignTest.compile(flow);
        assertEquals("response",DatastoreChecks.plan(DatastoreChecks.of(ir.steps().getFirst()).getFirst()).expect().value().source());
        assertFalse(ir.initialContext().containsKey("api.status"));
    }
}
