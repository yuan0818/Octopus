package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.yuan.octopus.scenario.testing.TestingJson.canonical;

class StepModelContextTest {
    @Test void casePlanningUsesTheSameEvidenceBudgetWithoutStepMemoriesAndPreservesCallsAndOracles() {
        var context = new LinkedHashMap<String, Object>();
        context.put("calls", List.of(Map.of("id", "analysis", "responses", List.of(200, 400, 404))));
        context.put("existingCases", List.of(Map.of("assertions", "preserve human expectations")));
        context.put("sources", List.of(source("large-file", "REPOSITORY_CODE", "<&>".repeat(100_000), true),
                source("method", "METHOD_CODE", "task.setStatus(COMPLETED);", false)));
        var fitted = ModelEvidenceContext.fit(context, Set.of());
        assertTrue(new com.google.gson.Gson().toJson(fitted).length() < 230_000);
        assertSame(context.get("calls"), fitted.get("calls")); assertSame(context.get("existingCases"), fitted.get("existingCases"));
        assertTrue(canonical(fitted).contains("task.setStatus(COMPLETED)"));
        assertFalse(fitted.containsKey("upstreamMemories"));
    }
    @Test void longChainFitsGatewayEscapingBudgetAndKeepsCurrentContractFocusedSourceAndBindingStructure() {
        var sources = new ArrayList<RepositoryCatalogClient.SourceEvidence>();
        for (int i = 0; i < 80; i++) sources.add(source("file" + i, "SOURCE_FILE", "<&='>".repeat(2800), true));
        sources.add(source("terminal-method", "METHOD_CODE", "line\n".repeat(1000) + "task.setStatus(COMPLETED);", false));
        sources.add(source("current-api", "ENTRY_METHOD", "return ResponseEntity.ok(task);", false));
        var memories = new ArrayList<StepMemoryService.View>();
        for (int i = 0; i < 60; i++) memories.add(new StepMemoryService.View("m" + i, "n" + i, "WORKING", "fixture", "now",
                new StepMemoryService.Memory("summary".repeat(400), Collections.nCopies(20, "decision".repeat(180)), List.of("known gap"), List.of(), List.of(), List.of(), "op@v1")));
        var path = Map.of("availableContext", Map.of("task.id", "string", "analysis.projectPath", "string"),
                "upstreamOutputs", List.of(Map.of("nodeId", "n0", "outputs", List.of("task.id"))));
        var context = new LinkedHashMap<String, Object>();
        context.put("sources", sources); context.put("upstreamMemories", memories); context.put("path", path);
        context.put("operation", Map.of("responseSchema", Map.of("200", Map.of("type", "object"))));
        String original = canonical(context);
        var fitted = ModelEvidenceContext.fit(context, Set.of("current-api"));
        assertTrue(new com.google.gson.Gson().toJson(fitted).length() < 230_000);
        assertEquals(path, fitted.get("path")); assertSame(context.get("operation"), fitted.get("operation"));
        assertEquals(50, ((List<?>) fitted.get("upstreamMemories")).size());
        assertTrue(canonical(fitted).contains("task.setStatus(COMPLETED)"));
        assertTrue(canonical(fitted).contains("ResponseEntity.ok(task)"));
        assertTrue(canonical(fitted).contains("known gap"));
        assertEquals(original, canonical(context), "Stored evidence and memories must remain complete");
        context.put("patchFeedback", Map.of("message", "repair".repeat(5000)));
        assertTrue(new com.google.gson.Gson().toJson(ModelEvidenceContext.fit(context, Set.of("current-api"))).length() < 230_000);
    }
    @Test void oversizedStructureFailsAsContextIssueBeforeCallingGateway() {
        var context = Map.<String, Object>of("sources", List.of(), "upstreamMemories", List.of(), "path", Map.of("schema", "x".repeat(250_000)));
        var failure = assertThrows(FlowFailure.class, () -> ModelEvidenceContext.fit(context, Set.of()));
        assertEquals(FlowFailure.Code.CONTEXT_UNAVAILABLE, failure.code);
        assertTrue(failure.getMessage().contains("输入预算"));
    }
    private static RepositoryCatalogClient.SourceEvidence source(String id, String kind, String text, boolean truncated) {
        return new RepositoryCatalogClient.SourceEvidence(id, 1, "a".repeat(40), id + ".java", 1, 3000, kind, text, truncated);
    }
}
