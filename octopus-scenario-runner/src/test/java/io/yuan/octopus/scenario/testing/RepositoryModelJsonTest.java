package io.yuan.octopus.scenario.testing;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static io.yuan.octopus.scenario.testing.RepositoryAnalysisWorkflow.*;
class RepositoryModelJsonTest {
    @org.junit.jupiter.api.Test void missingNestedClosureReportsPositionWithoutRepairingOrLeakingValues() {
        String invalid="{\"testItems\":[{\"title\":\"private-value [ }\",\"execution\":{\"calls\":[]}}],\"questions\":[]}";
        invalid=invalid.replace("[]}}]","[]}]");
        final String raw=invalid;
        var error=org.junit.jupiter.api.Assertions.assertThrows(FlowFailure.class,()->RepositoryModelJson.parse(new FlowModelClient.Response(raw,"fixture"),ApiTestPlanningService.Decision.class));
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("此处应先闭合 }"));
        org.junit.jupiter.api.Assertions.assertFalse(error.getMessage().contains("private-value"));
    }
    @Test void truncatedOutputIsNeverAcceptedEvenWhenTheJsonPrefixIsValid() {
        for(String reason:new String[]{"length","max_tokens"})for(String content:new String[]{"","{\"action\":\"LIST\"}"}) {
            var response=new FlowModelClient.Response(content,"fixture",reason,16000,16000);
            var error=assertThrows(FlowFailure.class,()->parse(response,Decision.class));assertTrue(error.getMessage().contains("OUTPUT_TRUNCATED"));
            var diagnostic=RepositoryModelJson.diagnostic(response,Decision.class,error);
            assertEquals(reason,diagnostic.get("finishReason"));assertEquals(16000,diagnostic.get("completionTokens"));assertEquals(16000,diagnostic.get("maxOutputTokens"));
        }
        var legacy=TestingJson.read("{\"content\":\"{}\",\"model\":\"old\"}",FlowModelClient.Response.class);
        assertNull(legacy.finishReason());assertFalse(legacy.outputTruncated());
    }
    FlowModelClient.Response response(String text){return new FlowModelClient.Response(text,"fixture");}
    @Test void acceptsOnlyCompleteObjectsAndHandlesCodeFences() {
        assertEquals("LIST",parse(response("```json\n{\"action\":\"LIST\",\"offset\":0}\n```"),Decision.class).action());
        for(String text:new String[]{"", "{\"action\":", "[]", "{\"action\":\"DONE\"} trailing", "{action:'DONE'}"}) {
            var error=assertThrows(FlowFailure.class,()->parse(response(text),Decision.class));
            assertEquals(FlowFailure.Code.MODEL_RESPONSE_INVALID,error.code);
        }
    }
    @Test void reportsKnownSchemaPathsWithoutEchoingPrivateModelTextOrUnknownFieldNames() {
        var wrong=assertThrows(FlowFailure.class,()->parse(response("{\"action\":\"DONE\",\"memory\":{\"modules\":\"PRIVATE_MODEL_VALUE\"}}"),Decision.class));
        assertTrue(wrong.getMessage().contains("Decision.memory.modules 应为数组"));assertFalse(wrong.getMessage().contains("PRIVATE_MODEL_VALUE"));
        var extra=assertThrows(FlowFailure.class,()->parse(response("{\"action\":\"DONE\",\"PRIVATE_FIELD\":\"PRIVATE_VALUE\"}"),Decision.class));
        assertTrue(extra.getMessage().contains("SCHEMA_FIELD"));assertFalse(extra.getMessage().contains("PRIVATE_"));
        assertTrue(extra.getMessage().contains("field#2"));assertTrue(extra.getMessage().contains("action、files、prefix、query、offset、memory"));
        var numeric=assertThrows(FlowFailure.class,()->parse(response("{\"action\":\"LIST\",\"offset\":0.5}"),Decision.class));
        assertTrue(numeric.getMessage().contains("整数"));
    }
    @Test void diagnosticsLocateFlattenedReportsAndNeverRetainModelValues() {
        var response=response("{\"action\":\"DONE\",\"summary\":\"PRIVATE_VALUE\",\"PRIVATE_FIELD\":{\"nested\":\"PRIVATE_CONTENT\"}}");
        var error=assertThrows(FlowFailure.class,()->parse(response,Decision.class));
        assertTrue(error.getMessage().contains("field#2（summary）"));
        var diagnostic=RepositoryModelJson.diagnostic(response,Decision.class,error);
        String text=TestingJson.canonical(diagnostic);
        assertTrue(text.contains("field#2:summary"));assertTrue(text.contains("field#3:<unknown>"));
        assertFalse(text.contains("PRIVATE"));assertEquals(response.content().length(),diagnostic.get("responseCharacters"));
        assertEquals(64,diagnostic.get("responseHash").toString().length());
        var broken=response("{\"PRIVATE_FIELD\":");
        var brokenError=assertThrows(FlowFailure.class,()->parse(broken,Decision.class));
        assertFalse(TestingJson.canonical(RepositoryModelJson.diagnostic(broken,Decision.class,brokenError)).contains("PRIVATE"));
    }
    @Test void outputSchemasMatchAllRuntimeRecordFieldsAndDisallowAdditionalProperties() {
        assertSchema(io.yuan.octopus.infra.common.RepositoryAnalysisOutput.schema("PLAN"),Plan.class);
        assertSchema(io.yuan.octopus.infra.common.RepositoryAnalysisOutput.schema("ANALYZE"),Decision.class);
        assertSchema(io.yuan.octopus.infra.common.RepositoryAnalysisOutput.schema("SYNTHESIZE"),Synthesis.class);
    }
    @SuppressWarnings("unchecked") private static void assertSchema(java.util.Map<String,Object> schema,java.lang.reflect.Type type) {
        if(type instanceof java.lang.reflect.ParameterizedType p) {
            assertSchema((java.util.Map<String,Object>)schema.get("items"),p.getActualTypeArguments()[0]);return;
        }
        if(type instanceof Class<?> c && c.isRecord()) {
            var properties=(java.util.Map<String,Object>)schema.get("properties");
            var names=java.util.Arrays.stream(c.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName).collect(java.util.stream.Collectors.toSet());
            assertEquals(names,properties.keySet());assertEquals(names,new java.util.HashSet<>((java.util.List<String>)schema.get("required")));
            assertEquals(false,schema.get("additionalProperties"));
            for(var field:c.getRecordComponents())assertSchema((java.util.Map<String,Object>)properties.get(field.getName()),field.getGenericType());
        } else {
            String expected=type==String.class?"string":type==Boolean.class || type==boolean.class?"boolean":"integer";
            assertTrue(expected.equals(schema.get("type")) || schema.get("type") instanceof java.util.List<?> values && values.contains(expected));
        }
    }
}
