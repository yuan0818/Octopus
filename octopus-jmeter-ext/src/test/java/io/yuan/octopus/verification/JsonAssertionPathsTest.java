package io.yuan.octopus.verification;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonAssertionPathsTest {
    @Test void traversesOnlyNamedPropertiesAcrossNestedArrays() {
        var body = Map.of("teams", List.of(Map.of("people", List.of(Map.of("role", "reader", "other", "admin"), Map.of("role", "writer"))), Map.of("people", List.of(Map.of("role", "owner")))));
        assertEquals(List.of("reader", "writer", "owner"), JsonAssertionPaths.select(body, "$.body.teams[*].people[*].role"));
        assertEquals("writer", JsonAssertionPaths.select(body, "$.teams[0].people[1].role"));
    }

    @Test void missingIsNotNullAndWildcardsDoNotIgnoreMissingProperties() {
        var item = new HashMap<String, Object>(); item.put("value", null);
        assertEquals(Arrays.asList((Object) null), JsonAssertionPaths.select(Map.of("items", List.of(item)), "$.items[*].value"));
        assertThrows(IllegalArgumentException.class, () -> JsonAssertionPaths.select(Map.of("items", List.of(item, Map.of("other", 1))), "$.items[*].value"));
        assertEquals(List.of(), JsonAssertionPaths.select(Map.of("items", List.of()), "$.items[*].value"));
    }

    @Test void malformedOrRecursivePathsCannotBePartiallyExecuted() {
        for (String path : List.of("$.items[*]oops.id", "$..id", "$.items[?(@.id)]", "$.items.*.id", "$.items[-1]", "$.items[0:2]")) {
            assertThrows(IllegalArgumentException.class, () -> JsonAssertionPaths.select(Map.of(), path), path);
        }
        assertThrows(IllegalArgumentException.class, () -> JsonAssertionPaths.target("JSON_EQUALS", "$.items[*].id", 1));
    }

    @Test void normalizesLegacyFieldWithoutGuessingByExpectedValue() {
        assertEquals("$.items[*].code", JsonAssertionPaths.target("JSON_CONTAINS_CONTEXT", "$.items", Map.of("field", "code")));
        assertEquals("$.items[*].code", JsonAssertionPaths.target("JSON_CONTAINS", "$.items[*].code", "ok"));
        assertEquals("$.tags[*]", JsonAssertionPaths.target("JSON_CONTAINS", "$.tags", "ok"));
        assertThrows(IllegalArgumentException.class, () -> JsonAssertionPaths.requirePropertyValues(List.of(Map.of("code", "ok"))));
        assertThrows(IllegalArgumentException.class, () -> JsonAssertionPaths.target("JSON_CONTAINS_CONTEXT", "$.items[*].code", Map.of("field", "other")));
    }

    @Test void literalBodyPropertyKeepsItsMeaningForRuntimeAndSchema() {
        assertEquals(2, JsonAssertionPaths.select(Map.of("body", Map.of("id", 2), "id", 3), "$.body.id"));
        var leaf = Map.of("type", "integer");
        var schema = Map.of("properties", Map.of("body", Map.of("properties", Map.of("id", leaf))));
        assertEquals(leaf, JsonAssertionPaths.schemaAt(schema, "$.body.id"));
    }
}
