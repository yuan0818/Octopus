package io.yuan.octopus.scenario.testing;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;

/** G1：诊断上下文保留完整的已脱敏证据，但总量受预算约束，省略与截断必须显式标明。 */
class RunTriageBudgetTest {
    @Test void selectedWindowKeepsLargeEvidenceWhileSmallWindowCutsChineseEvidence() {
        String body = "汉".repeat(300000);
        var report = new JmeterProcessExecutor.Result("COMPLETED", "FAIL", List.of(http("pay", false, "500", body)), null);
        for (int window : List.of(256000, 512000, 1000000)) {
            int budget = io.yuan.octopus.infra.common.ModelContextLimits.budget(window, 32768).inputTokens();
            var context = new LinkedHashMap<String,Object>(Map.of("samples", List.of()));
            var result = RunTriageService.budgetSamplesForModel(report, ir(), context, budget, 0);
            context.put("samples", result.samples()); context.put("deterministicSignals", result.signals());
            assertTrue(io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context) <= budget);
            assertEquals(window == 1000000 ? "COMPLETE" : "TRUNCATED", bySample(result, "step:pay").get("evidenceCompleteness"));
        }
    }
    private static final Operation OP = new Operation("create", "v1", "shop", "order", "POST", "/orders",
            Map.of(), Map.of(), Map.of(), List.of(), new Source("openapi", "x", "d"), List.of(), null);

    private static TestIR ir() {
        var create = new Step("create", "create@v1", Map.of(), List.of(new Output("order.id", "$.id", "string", false)),
                List.of(), List.of(new Assertion("st", "STATUS_EQUALS", null, 201)), 0);
        var list = new Step("list", "create@v1", Map.of(), List.of(), List.of(), List.of(), 0);
        var pay = new Step("pay", "create@v1", Map.of("id", new Binding("context", "order.id")), List.of(), List.of(),
                List.of(new Assertion("st2", "STATUS_EQUALS", null, 200)), 0);
        return new TestIR("0.1", "f.tp", "f", 1, "h", "tp", "o", Map.of(), List.of(OP), List.of(), List.of(create, list, pay), List.of(),
                List.of("http", "json"), null, List.of());
    }

    private static JmeterProcessExecutor.Sample http(String step, boolean success, String status, String responseBody) {
        var request = new JmeterProcessExecutor.RequestEvidence("POST", "http://svc/" + step, "Content-Type: application/json",
                "{\"step\":\"" + step + "\"}", 16, false, false, "CAPTURED", "application/json", null);
        var response = new JmeterProcessExecutor.ResponseEvidence(status, "Content-Type: application/json", responseBody, "text",
                "application/json", responseBody.length(), false, false, "CAPTURED", null);
        return new JmeterProcessExecutor.Sample("step:" + step, success, status, 5, success ? "" : "st2", request, response, List.of());
    }

    private static Map<String, Object> bySample(RunTriageService.BudgetedSamples out, String label) {
        return out.samples().stream().filter(row -> label.equals(row.get("label"))).findFirst().orElseThrow();
    }

    @Test
    void failedStepsAndTheirInputProducersGetFullEvidenceOthersOnlyASummary() {
        var report = new JmeterProcessExecutor.Result("COMPLETED", "FAIL", List.of(
                http("create", true, "201", "{\"id\":\"o-1\",\"pad\":\"" + "x".repeat(3000) + "\"}"),
                http("list", true, "200", "{\"items\":[\"" + "y".repeat(3000) + "\"]}"),
                http("pay", false, "409", "{\"error\":\"" + "z".repeat(20_000) + "\"}")), null);
        var out = RunTriageService.budgetSamples(report, ir(), new LinkedHashMap<>(Map.of("samples", List.of())), 60_000);

        assertEquals(List.of("step:create", "step:list", "step:pay"), out.samples().stream().map(row -> row.get("label")).toList());
        assertEquals("COMPLETE", bySample(out, "step:pay").get("evidenceCompleteness"));
        assertNotNull(bySample(out, "step:pay").get("response"));
        assertEquals("COMPLETE", bySample(out, "step:create").get("evidenceCompleteness"));
        assertNotNull(bySample(out, "step:create").get("response"));
        assertEquals("SUMMARY_ONLY", bySample(out, "step:list").get("evidenceCompleteness"));
        assertNull(bySample(out, "step:list").get("response"));
        assertTrue(out.signals().isEmpty());
    }

    @Test
    void oversizedFailingEvidenceIsCutToTheBudgetAndFlagged() {
        String body = "{\"items\":\"" + "<q>".repeat(80_000) + "\"}";
        var report = new JmeterProcessExecutor.Result("COMPLETED", "FAIL", List.of(
                http("create", true, "201", "{\"id\":\"o-1\"}"), http("pay", false, "500", body)), null);
        var context = new LinkedHashMap<String, Object>(Map.of("samples", List.of()));
        int budget = 50_000;
        var out = RunTriageService.budgetSamples(report, ir(), context, budget);
        context.put("samples", out.samples());

        assertTrue(new com.google.gson.Gson().toJson(context).length() <= budget);
        var pay = bySample(out, "step:pay");
        assertEquals("TRUNCATED", pay.get("evidenceCompleteness"));
        assertNotNull(pay.get("request"));
        assertTrue(((JmeterProcessExecutor.ResponseEvidence) pay.get("response")).truncated());
        assertTrue(out.signals().stream().anyMatch(signal -> signal.startsWith("EVIDENCE_INCOMPLETE: step:pay → TRUNCATED")));
    }

    @Test
    void producersAreTracedTransitivelyThroughContextInputs() {
        assertEquals(Set.of("create"), RunTriageService.feedingSteps(ir(), Set.of("pay")));
        assertEquals(Set.of(), RunTriageService.feedingSteps(ir(), Set.of("list")));
        assertEquals("pay", RunTriageService.stepId("verify:pay:a1"));
        assertNull(RunTriageService.stepId("summary"));
    }

    @Test
    void reportsWithoutCapturedEvidenceAreFlaggedAsIncomplete() {
        var run = new BusinessTestRun();
        run.id = "r"; run.state = "COMPLETED"; run.verdict = "FAIL"; run.createdAt = Instant.now();
        var report = new JmeterProcessExecutor.Result("COMPLETED", "FAIL",
                List.of(new JmeterProcessExecutor.Sample("step:pay", false, "409", 5, "st2")), null);
        assertTrue(RunTriageService.signals(run, report).contains("EVIDENCE_INCOMPLETE: step:pay → UNAVAILABLE"));
    }
}
