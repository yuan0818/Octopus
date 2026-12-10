package io.yuan.octopus.verification;

import com.google.gson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static io.yuan.octopus.verification.ResponseVerification.*;

class NullEquivalenceTest {
    final Gson json=new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    final ResponseVerificationTest fixture=new ResponseVerificationTest();
    Object value(String text) {return json.fromJson(text,Object.class);}
    String withRules(String rules) {return ResponseVerificationTest.PLAN.replace("\"timeoutMillis\":1000", "\"timeoutMillis\":1000,\"nullEquivalences\":"+rules);}
    Plan compatible() {return parse(withRules("[{\"path\":\"$.data[*].note\",\"reason\":\"Contract permits omission of null note\"}]"));}

    @Test void optInIsSymmetricAndRecordsConcretePathWithoutMutatingEvidence() {
        var p=compatible();Object original=fixture.expected();String raw=json.toJson(original);
        Object omitted=value(raw.replace("\"note\":null,", ""));
        for(boolean reverse:List.of(false,true)) {
            var c=compareDetailed(p,reverse?omitted:original,reverse?original:omitted);
            assertTrue(c.differences().isEmpty());assertEquals(1,c.equivalences().size());
            var e=c.equivalences().getFirst();assertEquals("$.data[key=[1]].note",e.path());
            assertEquals(!reverse,e.expectedPresent());assertEquals(reverse,e.actualPresent());
            assertEquals("Contract permits omission of null note",e.reason());
        }
        assertEquals(raw,json.toJson(original));
        assertFalse(((Map<?,?>)((List<?>)((Map<?,?>)omitted).get("data")).getFirst()).containsKey("note"));
        assertTrue(compareDetailed(p,original,original).equivalences().isEmpty());
    }
    @Test void legacyAbsentNullAndEmptyPoliciesRemainStrict() {
        Object omitted=value(json.toJson(fixture.expected()).replace("\"note\":null,", ""));
        for(String plan:List.of(ResponseVerificationTest.PLAN,withRules("null"),withRules("[]"))) {
            var c=compareDetailed(parse(plan),fixture.expected(),omitted);
            assertEquals("MISSING_FIELD",c.differences().getFirst().reason());assertTrue(c.equivalences().isEmpty());
        }
    }
    @Test void compatibilityDoesNotHideValuesOtherFieldsOrMissingRecords() {
        String raw=json.toJson(fixture.expected());var p=compatible();
        for(var replacement:List.of("\"\"","\"null\"","0","false","{}","[]"))
            assertFalse(compare(p,fixture.expected(),value(raw.replace("\"note\":null","\"note\":"+replacement))).isEmpty());
        assertFalse(compare(p,fixture.expected(),value(raw.replace("\"note\":\"hello\",", ""))).isEmpty());
        assertFalse(compare(p,fixture.expected(),value(raw.replace("\"createdAt\":\"2026-12-07T12:00\",", ""))).isEmpty());
        assertFalse(compare(p,fixture.expected(),value("{\"data\":[]}")).isEmpty());
        var rows=(List<?>)((Map<?,?>)fixture.expected()).get("data");
        assertFalse(compare(p,fixture.expected(),Map.of("data",List.of(rows.getFirst()))).isEmpty());
    }
    @Test void malformedBroadUnmappedIdentityOrUnexplainedRulesAreRejected() {
        for(String rules:List.of("true","{}","[null]","[{\"path\":true,\"reason\":\"x\"}]",
                "[{\"path\":\"$.data[*].note\"}]","[{\"path\":\"$.data[*].note\",\"reason\":7}]",
                "[{\"path\":\"$.data[*].note\",\"reason\":\" \"}]",
                "[{\"path\":\"$\",\"reason\":\"x\"}]","[{\"path\":\"$.data[*]\",\"reason\":\"x\"}]",
                "[{\"path\":\"$.data[*].unknown\",\"reason\":\"x\"}]","[{\"path\":\"$.data[*].id\",\"reason\":\"x\"}]",
                "[{\"path\":\"$.data[*].note\",\"reason\":\"x\",\"ignoreAll\":true}]",
                "[{\"path\":\"$.data[*].note\",\"reason\":\"x\"},{\"path\":\"$.data[*].note\",\"reason\":\"y\"}]"))
            assertThrows(RuntimeException.class,()->parse(withRules(rules)),rules);
    }
    @Test void toolAndRedisRuntimePreserveRulesAndSurfaceAppliedEquivalencesAlongsideDefects() throws Exception {
        String plan="""
            {"reads":[{"id":"cache","kind":"REDIS","connection":{"repositoryKey":"r","modulePath":"m","connectionId":"c"},"sql":null,
              "redis":{"command":"GET","keyPrefix":"task:","key":{"source":"context","value":"id"},"field":null}}],
              "expected":{"$json":{"read":"cache","path":"$.value"}},"arrays":[],"times":[],"timeoutMillis":1000,
              "nullEquivalences":[{"path":"$.data.note","reason":"Explicit optional field"}]}
            """;
        var prepared=VerificationTools.prepare("verify.response@1",Map.of("plan",json.fromJson(plan,Map.class)));
        var check=(Map<?,?>)prepared.get("check");var p=parse((String)check.get("expectedJson"));
        Object cached=value("{\"data\":{\"note\":null,\"id\":5}}");
        for(boolean bad:List.of(false,true)) {
            var result=ResponseVerificationRuntime.observe(p,value("{\"data\":{\"id\":"+(bad?6:5)+"}}"),(r,n)->Map.of("value",cached));
            assertEquals(!bad,result.success());assertEquals(1,result.equivalences().size());
            assertEquals(bad?1:0,result.differences().size());
            assertTrue(result.message().contains("explicit null omission"));
        }
    }
}
