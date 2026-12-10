package io.yuan.octopus.review.service;

import com.google.gson.*;
import io.yuan.octopus.review.adapter.LLMAdapter;
import io.yuan.octopus.review.dto.LLMConfig;
import io.yuan.octopus.review.model.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VerificationOutputSchemasTest {
    final Gson json=new Gson();
    Map<String,Object> context(String kind) {
        return Map.of("connection",Map.of("kind",kind),"variables",Map.of("order.id","string","expected.count","integer","limit","number","present","boolean"));
    }
    JsonObject draft(String kind,String query,String expectation) {
        return JsonParser.parseString("{\"plan\":{\"kind\":\""+kind+"\",\"connection\":{\"repositoryKey\":\"repo\",\"modulePath\":\"module\",\"connectionId\":\"db\"},\"description\":\"业务验证\","
                +query+",\"kafka\":null,\"expect\":"+expectation+",\"timeoutMillis\":1000,\"retry\":null},\"questions\":[],\"assumptions\":[]}").getAsJsonObject();
    }
    JsonObject count(String value) {
        return draft("SQL","\"sql\":{\"table\":\"orders\",\"columns\":[],\"count\":true,\"where\":[{\"column\":\"id\",\"operator\":\"EQ\",\"value\":{\"source\":\"context\",\"value\":\"order.id\"}}]},\"redis\":null",
                "{\"path\":\"$.rows[0].count\",\"operator\":\"EQ\",\"value\":"+value+"}");
    }
    boolean accepts(String kind,JsonElement value) {return accepts(json.toJsonTree(VerificationOutputSchemas.schema(context(kind))).getAsJsonObject(),value);}

    @Test void explicitRetryRequiresTypedLimitsAndReasonWhileNullRemainsSingleRound() {
        var response=count("{\"source\":\"literal\",\"value\":1}");
        assertTrue(accepts("mysql",response));
        var plan=response.getAsJsonObject("plan");
        plan.add("retry",JsonParser.parseString("{\"maxAttempts\":3,\"intervalMillis\":250,\"reason\":\"异步落库\"}"));
        assertTrue(accepts("mysql",response));
        plan.getAsJsonObject("retry").remove("reason");assertFalse(accepts("mysql",response));
        plan.getAsJsonObject("retry").addProperty("reason","异步落库");
        plan.getAsJsonObject("retry").addProperty("maxAttempts","3");assertFalse(accepts("mysql",response));
    }

    @Test void countSchemaRejectsTheObservedQuotedOneWithoutCoercingOtherStrings() {
        assertTrue(accepts("mysql",count("{\"source\":\"literal\",\"value\":1}")));
        assertFalse(accepts("mysql",count("{\"source\":\"literal\",\"value\":\"1\"}")));
        assertFalse(accepts("mysql",count("{\"source\":\"literal\",\"value\":true}")));
        assertFalse(accepts("mysql",count("null")));
        var text=draft("SQL","\"sql\":{\"table\":\"orders\",\"columns\":[\"code\"],\"count\":false,\"where\":[{\"column\":\"id\",\"operator\":\"EQ\",\"value\":{\"source\":\"literal\",\"value\":\"001\"}}]},\"redis\":null",
                "{\"path\":\"$.rows[0].code\",\"operator\":\"EQ\",\"value\":{\"source\":\"literal\",\"value\":\"001\"}}");
        assertTrue(accepts("mysql",text));
    }
    @Test void numericContextsAreRestrictedToDeclaredNumericVariables() {
        for(String name:List.of("expected.count","limit"))assertTrue(accepts("postgresql",count("{\"source\":\"context\",\"value\":\""+name+"\"}")));
        for(String name:List.of("order.id","present","invented"))assertFalse(accepts("mysql",count("{\"source\":\"context\",\"value\":\""+name+"\"}")));
    }
    @Test void responseComparisonsOnlyUseExplicitCurrentOutputsOnValueQueries() {
        var context=new HashMap<>(context("mysql"));
        context.put("responseVariables",Map.of("order.id","string"));
        var schema=json.toJsonTree(VerificationOutputSchemas.schema(context)).getAsJsonObject();
        var response=count("{\"source\":\"response\",\"value\":\"order.id\"}");
        assertFalse(accepts(schema,response));
        var plan=response.getAsJsonObject("plan");plan.getAsJsonObject("sql").addProperty("count",false);
        plan.getAsJsonObject("sql").add("columns",json.toJsonTree(List.of("code")));
        plan.getAsJsonObject("expect").addProperty("path","$.rows[0].code");
        assertTrue(accepts(schema,response));
        assertFalse(accepts("mysql",response),"No current response outputs were supplied");
        plan.getAsJsonObject("expect").getAsJsonObject("value").addProperty("value","expected.count");
        assertFalse(accepts(schema,response),"An environment variable is not a response output");
    }
    @Test void redisScalarBranchesCannotFallThroughToGenericStringExpectation() {
        for(String command:List.of("TTL","EXISTS")) {
            String query="\"sql\":null,\"redis\":{\"command\":\""+command+"\",\"keyPrefix\":\"order:\",\"key\":{\"source\":\"context\",\"value\":\"order.id\"},\"field\":null}";
            String value=command.equals("TTL")?"120":"true";
            String expect="{\"path\":\"$.value\",\"operator\":\"EQ\",\"value\":{\"source\":\"literal\",\"value\":"+value+"}}";
            assertTrue(accepts("redis",draft("REDIS",query,expect)));
            assertFalse(accepts("redis",draft("REDIS",query,expect.replace("\"value\":"+value,"\"value\":\""+value+"\""))));
        }
    }
    @Test void abstentionAndNoInventedNumericContextRemainExpressible() {
        assertTrue(accepts("mysql",JsonParser.parseString("{\"plan\":null,\"questions\":[\"请提供表和字段\"],\"assumptions\":[]}")));
        var schema=json.toJsonTree(VerificationOutputSchemas.schema(Map.of("connection",Map.of("kind","mysql"),"variables",Map.of("order.id","string")))).getAsJsonObject();
        assertTrue(accepts(schema,count("{\"source\":\"literal\",\"value\":1}")));
        assertFalse(accepts(schema,count("{\"source\":\"context\",\"value\":\"expected.count\"}")));
    }
    @Test void modelConfigurationControlsNativeOutputModeWithoutAlteringRawResponse() {
        for(String mode:List.of("none","json_object","json_schema")) {
            var config=new ModelConfig("fixture","deepseek","fixture","https://example.invalid",16000,0.2);config.setApiKey("fixture-only");config.setStructuredOutput(mode);
            var registry=mock(ModelRegistry.class);when(registry.getAllConfigs()).thenReturn(Map.of("fixture",config));
            var llm=mock(LLMIntegrationService.class);
            String raw=json.toJson(count("{\"source\":\"literal\",\"value\":\"1\"}"));
            when(llm.callOnce(anyString(),anyString(),any())).thenReturn(new LLMAdapter.LLMResponse(raw,"fixture",20,30,"stop"));
            var result=new BusinessFlowSuggestionService(registry,llm).verification(new BusinessFlowSuggestionService.VerificationRequest("fixture",context("mysql")));
            var capture=ArgumentCaptor.forClass(LLMConfig.class);var prompt=ArgumentCaptor.forClass(String.class);
            verify(llm,times(1)).callOnce(prompt.capture(),anyString(),capture.capture());
            assertEquals(raw,result.content(),"A bad output must not be silently converted or retried");
            assertTrue(prompt.getValue().contains(VerificationOutputSchemas.NAME));assertTrue(prompt.getValue().contains("JSON number"));
            var format=capture.getValue().getResponseFormat();
            if(mode.equals("none"))assertNull(format);
            else {assertEquals(mode,format.type());if(mode.equals("json_schema")){assertEquals(VerificationOutputSchemas.NAME,format.name());assertEquals(VerificationOutputSchemas.schema(context("mysql")),format.schema());}}
        }
    }

    /** Independent interpreter of the small JSON Schema subset emitted by this contract. No Gson coercions. */
    static boolean accepts(JsonObject schema,JsonElement value) {
        if(schema.has("anyOf"))return schema.getAsJsonArray("anyOf").asList().stream().anyMatch(s->accepts(s.getAsJsonObject(),value));
        var types=schema.get("type");
        if(types!=null) {
            var allowed=types.isJsonArray()?types.getAsJsonArray().asList().stream().map(JsonElement::getAsString).toList():List.of(types.getAsString());
            String actual=value==null || value.isJsonNull()?"null":value.isJsonObject()?"object":value.isJsonArray()?"array":value.getAsJsonPrimitive().isBoolean()?"boolean":value.getAsJsonPrimitive().isNumber()?"number":"string";
            if(!allowed.contains(actual) && !(actual.equals("number") && allowed.contains("integer") && value.getAsBigDecimal().stripTrailingZeros().scale()<=0))return false;
        }
        if(schema.has("enum") && !schema.getAsJsonArray("enum").contains(value))return false;
        if(value.isJsonObject()) {
            var properties=schema.getAsJsonObject("properties");if(properties==null)return false;
            for(var required:schema.getAsJsonArray("required"))if(!value.getAsJsonObject().has(required.getAsString()))return false;
            for(var entry:value.getAsJsonObject().entrySet())if(!properties.has(entry.getKey()) || !accepts(properties.getAsJsonObject(entry.getKey()),entry.getValue()))return false;
        }
        if(value.isJsonArray())for(var item:value.getAsJsonArray())if(!accepts(schema.getAsJsonObject("items"),item))return false;
        return true;
    }
}
