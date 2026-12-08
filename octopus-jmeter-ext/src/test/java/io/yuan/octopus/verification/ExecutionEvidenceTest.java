package io.yuan.octopus.verification;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExecutionEvidenceTest {
    @Test void datastoreTraceRetainsCompleteResultsAndRedactsBeforeCapture() {
        var recorder=new ExecutionEvidence(Map.of(),List.of(),Map.of());
        var attempt=new LinkedHashMap<String,Object>();attempt.put("status","RETURNED");attempt.put("resultPresent",true);
        attempt.put("query",Map.of("kind","SQL","statement","SELECT state FROM orders WHERE password = ?","parameters",List.of(Map.of("index",1,"column","password","value","private-value","sensitive",true))));
        attempt.put("result",Map.of("rows",List.of(Map.of("state","PAID","password","hidden")),"rowCount",1));
        var captured=recorder.datastoreAttempt("datastore-trace",ExecutionEvidence.Policy.defaults(),attempt);
        var query=(Map<?,?>)captured.get("query");var result=(Map<?,?>)captured.get("result");
        assertFalse(query.get("body").toString().contains("private-value"));assertEquals(true,query.get("redacted"));
        assertTrue(result.get("body").toString().contains("PAID"));assertFalse(result.get("body").toString().contains("hidden"));
        assertTrue(result.get("body").toString().contains("rowCount"));
        attempt.put("query",Map.of("kind","REDIS","command","GET","key","order:42"));
        attempt.put("result",null);
        var missing=recorder.datastoreAttempt("datastore-null",ExecutionEvidence.Policy.defaults(),attempt);
        assertEquals(true,missing.get("resultPresent"));assertEquals("null",((Map<?,?>)missing.get("result")).get("body"));
        attempt.put("result","{\"state\":\"PAID\",\"token\":\"hidden-token\"}");
        var redis=recorder.datastoreAttempt("datastore-json",ExecutionEvidence.Policy.defaults(),attempt);
        assertFalse(((Map<?,?>)redis.get("result")).get("body").toString().contains("hidden-token"));
        attempt.put("result","x".repeat(3000));
        var bounded=recorder.datastoreAttempt("datastore-limit",new ExecutionEvidence.Policy(1024,4096,List.of("application/json","text/")),attempt);
        assertEquals(true,((Map<?,?>)bounded.get("result")).get("truncated"));
    }
    @Test void datastoreEvidenceRetainsResolvedExpectedAndNullVersusMissing() {
        var plan = new VerificationPlan("REDIS",null,"check",null,null,null,
                new VerificationPlan.Expectation("$.value", "EQ",new VerificationPlan.Value("context","expected")),100);
        var document = new HashMap<String,Object>(); document.put("value",null);
        var observed = VerificationRuntime.observed(false,plan,document,Map.of("expected","ready"));
        assertTrue(observed.observation().actualPresent()); assertNull(observed.observation().actual());
        assertEquals("ready",observed.observation().expected());
        var missing = VerificationRuntime.observed(false,plan,Map.of(),Map.of("expected","ready"));
        assertFalse(missing.observation().actualPresent());
    }
    @Test void textResponsesStayIntactAndNestedSecretsAreMasked() {
        var recorder = new ExecutionEvidence(Map.of("private","the-secret"),List.of("private"),Map.of());
        assertEquals("<html>upstream unavailable</html>",recorder.body("<html>upstream unavailable</html>",false));
        assertEquals("{\"nested\":{\"token\":\"[REDACTED]\"},\"actual\":\"[REDACTED]\"}",
                recorder.body("{\"nested\":{\"token\":\"new-secret\"},\"actual\":\"the-secret\"}",true));
        assertEquals("[REDACTED]",recorder.body("{\"token\":\"incomplete",true));
    }

    @Test void captureRedactsBeforeTruncatingAtTheBodyLimit() {
        var policy = new ExecutionEvidence.Policy(1024, 4096, ExecutionEvidence.Policy.DEFAULT_CAPTURE_TYPES);
        var recorder = new ExecutionEvidence(Map.of("tok","SECRETVALUE123"),List.of("tok"),Map.of());
        String straddle = "a".repeat(1018) + "SECRETVALUE123" + "b".repeat(50);
        var captured = recorder.capture("redact-then-truncate", policy, straddle, null, "text/plain", false, false);
        String body = (String) captured.get("body");
        assertFalse(body.contains("SECR"));
        assertTrue(body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 1024);
        assertEquals(true, captured.get("truncated"));
        assertEquals(true, captured.get("redacted"));
        assertEquals((long) straddle.length(), captured.get("bodyBytes"));
    }
    @Test void excludedTypesKeepOnlySizeAndChecksum() {
        var recorder = new ExecutionEvidence(Map.of(),List.of(),Map.of());
        var png = recorder.capture("types", ExecutionEvidence.Policy.defaults(), null, new byte[]{1,2,3,4}, "image/png", true, false);
        assertEquals("TYPE_EXCLUDED", png.get("captureStatus"));
        assertNull(png.get("body"));
        assertEquals(4L, png.get("bodyBytes"));
        assertNotNull(png.get("sha256"));
        assertTrue(ExecutionEvidence.Policy.defaults().captures("application/problem+json; charset=UTF-8"));
        assertFalse(ExecutionEvidence.Policy.defaults().captures("application/octet-stream"));
    }
    @Test void formBodiesMaskSensitiveFieldsAndUntypedTextIsMaskedWhole() {
        var recorder = new ExecutionEvidence(Map.of(),List.of(),Map.of());
        var policy = ExecutionEvidence.Policy.defaults();
        assertEquals("user=kyle&password=[REDACTED]&access_token=[REDACTED]&page=1",
                recorder.capture("form", policy, "user=kyle&password=x1&access_token=y2&page=1", null, "application/x-www-form-urlencoded", false, true).get("body"));
        assertEquals("[REDACTED]", recorder.capture("form", policy, "plain text", null, null, false, true).get("body"));
    }
    @Test void runBudgetDropsLaterBodiesAndBoundsCheckValues() {
        var policy = new ExecutionEvidence.Policy(1024, 2600, ExecutionEvidence.Policy.DEFAULT_CAPTURE_TYPES);
        var recorder = new ExecutionEvidence(Map.of(),List.of(),Map.of());
        String kb = "x".repeat(1000);
        assertEquals("CAPTURED", recorder.capture("budget", policy, kb, null, "text/plain", false, false).get("captureStatus"));
        assertEquals("CAPTURED", recorder.capture("budget", policy, kb, null, "text/plain", false, false).get("captureStatus"));
        var third = recorder.capture("budget", policy, kb, null, "text/plain", false, false);
        assertEquals("RUN_BUDGET_EXCEEDED", third.get("captureStatus"));
        assertNull(third.get("body"));
        var checks = recorder.checks("check-values", policy, List.of(Map.of("id","a1","path","$.data","actual","y".repeat(5000),"expected",1)));
        var row = (Map<?,?>) checks.getFirst();
        assertEquals("TRUNCATED", row.get("valueCapture"));
        assertTrue(row.get("actual").toString().length() <= 1024);
    }
    @Test void invalidJmeterPropertiesFallBackToDefaults() {
        var properties = new Properties();
        properties.setProperty(ExecutionEvidence.Policy.MAX_BODY_PROPERTY, "nonsense");
        assertEquals(ExecutionEvidence.Policy.defaults(), ExecutionEvidence.Policy.from(properties));
        assertThrows(IllegalArgumentException.class, () -> new ExecutionEvidence.Policy(10, 20, List.of("text/")));
    }
}
