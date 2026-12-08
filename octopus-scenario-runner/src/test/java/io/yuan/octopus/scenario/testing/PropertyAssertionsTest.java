package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;

class PropertyAssertionsTest {
    private Operation operation() {
        var schema = Map.<String,Object>of("type", "object", "properties", Map.of("items", Map.of("type", "array", "items", Map.of("type", "object", "properties", Map.of("code", Map.of("type", "string"))))));
        return new Operation("list", "v1", "app", "service", "GET", "/items", Map.of(), Map.of(), Map.of("200", schema), List.of(), new Source("MANUAL", "fixture", "v1"), List.of(), null);
    }
    @Test void rejectsObjectArrayContainersInDesignCompilationAndManualValidation() {
        var check = new Assertion("code", "JSON_CONTAINS_CONTEXT", "$.body.items", Map.of("key", "wanted", "type", "string"));
        assertThrows(IllegalArgumentException.class, () -> PropertyAssertions.validate(check, operation(), 200));
        assertThrows(IllegalArgumentException.class, () -> DesignedCaseCompiler.materialize(item(check), Map.of(operation().ref(), operation()), "scope"));
        var path = new Assertion(check.id(), check.kind(), "$.body.items[*].code", check.expected());
        assertDoesNotThrow(() -> PropertyAssertions.validate(path, operation(), 200));
        var compiled = DesignedCaseCompiler.materialize(item(path), Map.of(operation().ref(), operation()), "scope");
        assertEquals(path, compiled.testPoints().getFirst().assertions().get("list").getLast());
        assertDoesNotThrow(() -> CaseDesign.validateTrace(compiled));
    }
    @Test void designValidationRejectsAmbiguousQuantifiersAndWholeObjectComparisons() {
        for (var check : List.of(new Assertion("bad", "JSON_EQUALS", "$.items[*].code", "ok"),
                new Assertion("bad", "JSON_CONTAINS", "$.items", Map.of("code", "ok")),
                new Assertion("bad", "JSON_CONTAINS_CONTEXT", "$.items", Map.of("key", "wanted", "type", "object")))) {
            assertThrows(IllegalArgumentException.class, () -> CaseDesign.validate(item(check).execution(), Set.of(operation().ref()), Set.of("S1")));
        }
    }
    @Test void irUsesPropertyValidationButOutputsRemainSingleValued() {
        var ir = TestingFixtures.ir(); var step = ir.steps().getFirst();
        var checks = new ArrayList<>(step.assertions());
        checks.add(new Assertion("membership", "JSON_CONTAINS", "$.items[*].code", "ok"));
        var changed = new Step(step.id(), step.operationRef(), step.inputs(), step.outputs(), step.states(), checks, 0);
        assertDoesNotThrow(() -> new IrValidator(new CapabilityRegistry()).validate(TestingFixtures.withSteps(ir, List.of(changed, ir.steps().getLast()))));
        assertThrows(IllegalArgumentException.class, () -> IrValidator.jsonPath("$.items[*].code"));
    }
    @Test void membershipRequiresAnExplicitOracleAtBothJsonBoundaries() {
        String missing = "{\"id\":\"check\",\"kind\":\"JSON_CONTAINS\",\"path\":\"$.items[*].value\"}";
        String explicit = missing.substring(0, missing.length()-1) + ",\"expected\":null}";
        assertThrows(IllegalArgumentException.class, () -> TestingJson.read(missing, Assertion.class));
        assertNull(TestingJson.read(explicit, Assertion.class).expected());
        var mapper = new tools.jackson.databind.json.JsonMapper();
        assertThrows(tools.jackson.databind.DatabindException.class, () -> mapper.readValue(missing, Assertion.class));
        assertNull(mapper.readValue(explicit, Assertion.class).expected());
    }
    @Test void modelFillUsesTheSamePropertyAndContextRulesAsDesignCompilation() {
        var reference = Map.of("key", "wanted", "type", "string");
        var original = new Assertion("code", "JSON_CONTAINS_CONTEXT", "$.body.items[*].code", reference);
        var flow = DesignedCaseCompiler.materialize(item(original), Map.of(operation().ref(), operation()), "scope");
        var request = new FlowSuggestionService.Request(flow, "test", "verify codes", "model", Map.of("wanted", "ok"), Map.of("list", List.of()));
        FlowFillValidator.validateRequest(request);
        for (String path : List.of("$.body.items[*].code", "$.body.items", "$.body.items[*].unknown")) {
            var patch = new FlowSuggestionService.Patch(List.of(new FlowSuggestionService.NodeFill("list", Map.of(), List.of())),
                    List.of(new FlowSuggestionService.AssertionFill(flow.testPoints().getFirst().id(), "list", new Assertion("extra", "JSON_CONTAINS_CONTEXT", path, reference))), List.of(), List.of());
            if (path.endsWith(".code")) assertEquals(3, FlowFillValidator.apply(request, patch, Map.of(operation().ref(), operation())).testPoints().getFirst().assertions().get("list").size());
            else assertThrows(IllegalArgumentException.class, () -> FlowFillValidator.apply(request, patch, Map.of(operation().ref(), operation())));
        }
    }
    private ApiTestPlanningService.Item item(Assertion a) {
        var design = new CaseDesign(List.of(new CaseDesign.Call("list", operation().ref(), List.of(), List.of(), 200,
                List.of(new CaseDesign.Check(a.id(), a.kind(), a.path(), TestingJson.canonical(a.expected()))), List.of("S1"))));
        return new ApiTestPlanningService.Item("case", "case", "NORMAL", List.of(), List.of("list"), List.of("code"), List.of("S1"), "API", List.of(), design);
    }
}
