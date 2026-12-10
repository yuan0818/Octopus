package io.yuan.octopus.scenario.testing;

import groovy.lang.Binding;
import groovy.lang.GroovyShell;
import org.apache.jmeter.protocol.http.sampler.HTTPSampleResult;
import org.apache.jmeter.threads.JMeterVariables;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RequestEvidenceTest {
    @TempDir Path directory;

    @Test void fullResponsePresenceSurvivesReportSerializationAndLegacyEvidenceRemainsUnknown() throws Exception {
        Files.writeString(directory.resolve("requests.jsonl"), """
                {"label":"verify:call:full","timestamp":10,"threadName":"worker","checks":[{"id":"missing","kind":"RESPONSE_DIFF","expected":null,"expectedPresent":false},{"id":"null","kind":"RESPONSE_DIFF","expected":null,"expectedPresent":true},{"id":"legacy","kind":"RESPONSE_DIFF","expected":null}]}
                """);
        var jtl=directory.resolve("results.jtl");
        Files.writeString(jtl,"timeStamp,elapsed,label,responseCode,threadName,success\n10,250,verify:call:full,VERIFY_MISMATCH,worker,false\n");
        var sample=JmeterProcessExecutor.readSamples(jtl).getFirst();
        assertEquals(Boolean.FALSE,sample.checks().get(0).expectedPresent());
        assertEquals(Boolean.TRUE,sample.checks().get(1).expectedPresent());
        assertNull(sample.checks().get(2).expectedPresent());
        assertTrue(TestingJson.canonical(sample).contains("\"expectedPresent\":false"));
    }

    @Test void datastoreAttemptsSurviveEvidenceMergeAndReportSerialization() throws Exception {
        Files.writeString(directory.resolve("requests.jsonl"), """
                {"label":"verify:call:cache","timestamp":10,"threadName":"worker","datastore":{"attemptCount":2,"omittedAttempts":0,"attempts":[{"status":"RETURNED","resultPresent":true,"query":{"body":"GET key"},"result":{"body":"null"}},{"status":"RETURNED","resultPresent":true,"query":{"body":"GET key"},"result":{"body":"ready"}}]}}
                {"label":"verify:call:cache","timestamp":10,"threadName":"worker","checks":[{"id":"cache","result":"PASS"}]}
                """);
        var jtl=directory.resolve("results.jtl");
        Files.writeString(jtl,"timeStamp,elapsed,label,responseCode,threadName,success\n10,250,verify:call:cache,200,worker,true\n");
        var sample=JmeterProcessExecutor.readSamples(jtl).getFirst();
        assertEquals(2,sample.datastore().attemptCount());assertEquals(2,sample.datastore().attempts().size());
        assertEquals("null",((Map<?,?>)sample.datastore().attempts().getFirst().get("result")).get("body"));
        assertEquals("PASS",sample.checks().getFirst().result());
        assertTrue(TestingJson.canonical(sample).contains("datastore"));
    }

    @Test void capturesResponseAndEveryOracleIncludingNullMissingAndFailures() throws Exception {
        var prev = new HTTPSampleResult();
        prev.setSampleLabel("step:call"); prev.setStampAndTime(1234, 25); prev.setThreadName("worker-1");
        prev.setHTTPMethod("GET"); prev.setURL(URI.create("http://example.test/item/42").toURL());
        prev.setRequestHeaders("Host: example.test"); prev.setResponseCode("200");
        prev.setResponseHeaders("HTTP/1.1 200 OK\nContent-Type: application/json\nSet-Cookie: session=private-cookie");
        prev.setContentType("application/json"); prev.setResponseData("{\"value\":null,\"token\":\"private-token\",\"count\":7}", "UTF-8");
        var props = new Properties(); props.setProperty("octopus.requestEvidenceFile", directory.resolve("requests.jsonl").toString());
        var vars = new JMeterVariables(); vars.putObject("oct.context", new HashMap<>());
        var assertionResult = new org.apache.jmeter.assertions.AssertionResult("oracle");
        var binding = new Binding(new HashMap<>(Map.of("prev", prev, "props", props, "vars", vars, "AssertionResult", assertionResult)));
        var assertions = List.of(Map.of("id","status","kind","STATUS_EQUALS","expected",200),
                Map.of("id","present","kind","JSON_EXISTS","path","$.value"),
                Map.of("id","different","kind","JSON_EQUALS","path","$.count","expected",8),
                Map.of("id","missing","kind","JSON_EXISTS","path","$.missing"),
                Map.of("id","token","kind","JSON_EXISTS","path","$.token"));
        var specs = Map.of("request", Map.of("hasBody",false,"sensitiveContextKeys",List.of(),"secretEnvironmentNames",Map.of()),
                "assert", Map.of("step",Map.of("id","call","assertions",assertions,"outputs",List.of(),"states",List.of()),"stateModels",List.of()));
        for (String script : List.of("request","assert")) {
            binding.setVariable("Parameters", Base64.getEncoder().encodeToString(TestingJson.canonical(specs.get(script)).getBytes(StandardCharsets.UTF_8)));
            try (var input = getClass().getResourceAsStream("/testing/" + script + ".groovy")) {
                new GroovyShell(getClass().getClassLoader(), binding).evaluate(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        var jtl=directory.resolve("results.jtl");
        Files.writeString(jtl,"timeStamp,elapsed,label,responseCode,threadName,success\n"+prev.getStartTime()+",25,step:call,200,worker-1,false\n");
        var sample=JmeterProcessExecutor.readSamples(jtl).getFirst();
        assertTrue(assertionResult.isFailure()); assertEquals(5,sample.checks().size());
        assertEquals("CAPTURED",sample.response().captureStatus());
        var checks=sample.checks().stream().collect(java.util.stream.Collectors.toMap(JmeterProcessExecutor.CheckEvidence::id,c->c));
        assertEquals("PASS",checks.get("status").result());
        assertTrue(checks.get("present").actualPresent()); assertNull(checks.get("present").actual());
        assertEquals("PASS",checks.get("present").result());
        assertEquals("FAIL",checks.get("different").result()); assertEquals("7",checks.get("different").actual().toString());
        assertFalse(checks.get("missing").actualPresent()); assertEquals("FAIL",checks.get("missing").result());
        assertEquals("[REDACTED]",checks.get("token").actual());
        String stored=Files.readString(directory.resolve("requests.jsonl"));
        assertFalse(stored.contains("private-cookie")); assertFalse(stored.contains("private-token"));
    }

    JmeterProcessExecutor.RequestEvidence capture(String method, String url, String headers, String body,
                                                Map<String, Object> context, List<String> sensitive) throws Exception {
        var prev = new HTTPSampleResult();
        prev.setSampleLabel("step:call"); prev.setStampAndTime(1234, 25); prev.setThreadName("worker-1");
        prev.setHTTPMethod(method); prev.setURL(URI.create(url).toURL());
        prev.setRequestHeaders(headers); prev.setQueryString(body); prev.setDataEncoding("UTF-8");
        var props = new Properties(); props.setProperty("octopus.requestEvidenceFile", directory.resolve("requests.jsonl").toString());
        var vars = new JMeterVariables(); vars.putObject("oct.context", context);
        var spec = Map.of("hasBody", !method.equals("GET"), "sensitiveContextKeys", sensitive, "secretEnvironmentNames", Map.of());
        var binding = new Binding(Map.of("prev", prev, "props", props, "vars", vars,
                "Parameters", Base64.getEncoder().encodeToString(TestingJson.canonical(spec).getBytes(StandardCharsets.UTF_8))));
        try (var input = getClass().getResourceAsStream("/testing/request.groovy")) {
            new GroovyShell(getClass().getClassLoader(), binding).evaluate(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        Files.writeString(directory.resolve("results.jtl"), "timeStamp,elapsed,label,responseCode,threadName,success,failureMessage\n" + prev.getStartTime() + ",25,step:call,200,worker-1,true,\n");
        return JmeterProcessExecutor.readSamples(directory.resolve("results.jtl")).getFirst().request();
    }

    @Test void preservesResolvedUrlHeadersAndExactNonSensitiveBody() throws Exception {
        String body = "{\n  \"projectPath\": \"/workspace/项目\", \"ids\": [1,2], \"active\": true\n}";
        var request = capture("POST", "http://example.test/tasks/42?q=a%20b&n=2", "Host: example.test\nContent-Type: application/json\nX-Tenant: qa", body, Map.of(), List.of());
        assertNotNull(request); assertEquals("CAPTURED", request.captureStatus());
        assertEquals("POST", request.method()); assertEquals("http://example.test/tasks/42?q=a%20b&n=2", request.url());
        assertTrue(request.headers().contains("X-Tenant: qa")); assertEquals(body, request.body());
        assertEquals(body.getBytes(StandardCharsets.UTF_8).length, request.bodyBytes()); assertFalse(request.redacted());
    }

    @Test void redactsCredentialsBeforePersistenceIncludingCustomFieldsAndEncodedValues() throws Exception {
        String secret = "private +/ value";
        var request = capture("POST", "http://example.test/tasks?token=raw-secret&custom=private%20%2B%2F%20value&n=2",
                "Authorization: Bearer raw-token\nCookie: session=raw-cookie\nX-Custom: " + secret + "\nX-Tenant: qa",
                "{\"nested\":{\"password\":\"raw-password\"},\"custom\":\"private +/ value\",\"count\":3}", Map.of("custom", secret), List.of("custom"));
        assertTrue(request.redacted()); assertTrue(request.url().endsWith("&n=2"));
        assertTrue(request.headers().contains("X-Tenant: qa")); assertTrue(request.body().contains("\"count\":3"));
        String persisted = Files.readString(directory.resolve("requests.jsonl"));
        for (String forbidden : List.of("raw-secret", "raw-token", "raw-cookie", "raw-password", secret, "private%20%2B%2F%20value"))
            assertFalse(persisted.contains(forbidden), forbidden);
    }

    @Test void getQueryIsNotMisreportedAsBodyAndMissingHeadersAreExplicit() throws Exception {
        var request = capture("GET", "http://example.test/tasks?q=value", "", "q=value", Map.of(), List.of());
        assertEquals("", request.body()); assertEquals("UNAVAILABLE", request.captureStatus());
    }

    @Test void redactsShortSensitiveValuesAsFieldsWithoutCorruptingUnrelatedValues() throws Exception {
        var request = capture("POST", "http://example.test/1?value=1&other=123", "X-Custom: 1\nX-Other: 123",
                "{\"value\":1,\"cipher\":\"abc1def\"}", Map.of("small", 1), List.of("small"));
        assertEquals("http://example.test/[REDACTED]?value=[REDACTED]&other=123", request.url());
        assertTrue(request.headers().contains("X-Custom: [REDACTED]"));
        assertTrue(request.body().contains("\"cipher\":\"abc1def\""));
        assertTrue(request.body().contains("\"value\":\"[REDACTED]\""));
    }

    @Test void truncatesBodiesBeyondTheConfiguredLimitAndKeepsTheOriginalSizeAndChecksum() throws Exception {
        String body = "{\"payload\":\"" + "x".repeat(1024 * 1024 + 10) + "\"}";
        var request = capture("POST", "http://example.test/large", "Content-Type: application/json", body, Map.of(), List.of());
        assertTrue(request.truncated()); assertEquals("CAPTURED", request.captureStatus());
        assertEquals(io.yuan.octopus.verification.ExecutionEvidence.Policy.DEFAULT_MAX_BODY_BYTES, request.body().getBytes(StandardCharsets.UTF_8).length);
        assertTrue(body.startsWith(request.body()));
        assertEquals(body.length(), request.bodyBytes()); assertEquals(64, request.sha256().length());
        assertEquals("application/json", request.contentType());
    }

    @Test void matchesParallelAndRepeatedCallsBySampleIdentityAndToleratesPartialCapture() throws Exception {
        Files.writeString(directory.resolve("requests.jsonl"), """
                {"label":"step:a","timestamp":20,"threadName":"second","request":{"url":"http://second"}}
                {"label":"step:a","timestamp":10,"threadName":"first","request":{"url":"http://first"}}
                {"label":"step:a","timestamp":30,"threadName":"first","request":{"url":"http://poll"}}
                {"partial":
                """);
        var jtl = directory.resolve("results.jtl");
        Files.writeString(jtl, "timeStamp,elapsed,label,responseCode,threadName,success\n10,1,step:a,200,first,true\n20,1,step:a,200,second,true\n30,1,step:a,200,first,true\n40,1,guard:b,CONTEXT_INVALID,first,false\n");
        var samples = JmeterProcessExecutor.readSamples(jtl);
        assertEquals(List.of("http://first", "http://second", "http://poll"), samples.subList(0, 3).stream().map(s -> s.request().url()).toList());
        assertNull(samples.getLast().request());
        Files.delete(directory.resolve("requests.jsonl"));
        assertTrue(JmeterProcessExecutor.readSamples(jtl).stream().allMatch(s -> s.request() == null));
    }
}
