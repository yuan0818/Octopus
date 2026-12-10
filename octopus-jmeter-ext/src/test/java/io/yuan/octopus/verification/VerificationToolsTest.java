package io.yuan.octopus.verification;

import com.google.gson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VerificationToolsTest {
    final Gson json=new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    Map<String,Object> arguments(String text) {return Map.of("plan",json.fromJson(text,Map.class));}
    @Test void preparedFullResponseRetainsNullArraysTimesAndStrictTypesInTheActualExecutor() {
        var prepared=VerificationTools.prepare("verify.response@1",arguments(ResponseVerificationTest.PLAN));
        assertEquals("NOT_EXECUTED",prepared.get("state"));
        var check=(Map<?,?>)prepared.get("check");assertEquals("DATASTORE_RESPONSE",check.get("kind"));assertNull(check.get("path"));
        var plan=ResponseVerification.parse((String)check.get("expectedJson"));
        var fixture=new ResponseVerificationTest();Object response=fixture.expected();
        assertTrue(ResponseVerification.compare(plan,response,response).isEmpty());
        var changed=json.fromJson(json.toJson(response).replace("\"note\":null,", ""),Object.class);
        assertEquals("MISSING_FIELD",ResponseVerification.compare(plan,response,changed).getFirst().reason());
        var wrongType=json.fromJson(json.toJson(response).replace("\"amount\":42", "\"amount\":\"42\""),Object.class);
        assertFalse(ResponseVerification.compare(plan,response,wrongType).isEmpty());
    }
    @Test void versionTypeAndInjectedExecutableFieldsAreRejectedAtToolBoundary() {
        assertThrows(IllegalArgumentException.class,()->VerificationTools.prepare("verify.response@2",arguments(ResponseVerificationTest.PLAN)));
        assertThrows(IllegalArgumentException.class,()->VerificationTools.prepare("verify.sql@1",arguments(ResponseVerificationTest.PLAN)));
        assertThrows(IllegalArgumentException.class,()->VerificationTools.prepare("verify.response@1",arguments(ResponseVerificationTest.PLAN.replace("\"count\":false", "\"count\":false,\"query\":\"SELECT * FROM orders\""))));
        var args=new HashMap<>(arguments(ResponseVerificationTest.PLAN));args.put("password","do-not-use");
        assertThrows(IllegalArgumentException.class,()->VerificationTools.prepare("verify.response@1",args));
    }
    @Test void countStaysNumericAndRedisToolsRejectSqlPlans() {
        String plan="""
            {"kind":"SQL","connection":{"repositoryKey":"repo","modulePath":"shop","connectionId":"db"},"description":"记录数",
            "sql":{"table":"orders","columns":[],"count":true,"where":[{"column":"id","operator":"EQ","value":{"source":"context","value":"id"}}]},
            "expect":{"path":"$.rows[0].count","operator":"EQ","value":{"source":"literal","value":1}},"timeoutMillis":1000}
            """;
        var check=(Map<?,?>)VerificationTools.prepare("verify.sql@1",arguments(plan)).get("check");
        assertInstanceOf(Number.class,VerificationJson.parse((String)check.get("expectedJson")).expect().value().value());
        assertThrows(IllegalArgumentException.class,()->VerificationTools.prepare("verify.sql@1",arguments(plan.replace("\"value\":1", "\"value\":\"1\""))));
        assertThrows(IllegalArgumentException.class,()->VerificationTools.prepare("verify.redis@1",arguments(plan)));
    }
}
