package io.yuan.octopus.verification;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import java.util.*;
import static io.yuan.octopus.verification.VerificationPlan.*;
import static io.yuan.octopus.verification.VerificationRules.*;
import static org.junit.jupiter.api.Assertions.*;

class DatastoreQueryTest {
    final Source source=new Source("repo","shop","db");
    Value lit(Object value){return new Value("literal",value);}
    Value ref(String name){return new Value("context",name);}
    VerificationPlan sql(Sql query,Expectation expectation){return new VerificationPlan("SQL",source,"验证本次订单",query,null,null,expectation,1000);}
    VerificationPlan redis(String command,String path,String operator,Object value) {
        return new VerificationPlan("REDIS",source,"验证本次缓存",null,new Redis(command,"order:",ref("order.id"),null),null,
                new Expectation(path,operator,value==null?null:lit(value)),1000);
    }
    @Test void nullFilterDoesNotConsumeAPlaceholderAndNullIsNotMissing() throws Exception {
        for(String dialect:List.of("mysql","postgresql"))try(var connection=DriverManager.getConnection("jdbc:h2:mem:null_"+UUID.randomUUID()+";MODE="+(dialect.equals("mysql")?"MySQL":"PostgreSQL")+";DATABASE_TO_LOWER=TRUE")) {
            connection.createStatement().execute("CREATE TABLE orders(id VARCHAR, status VARCHAR, deleted VARCHAR)");
            connection.createStatement().execute("INSERT INTO orders VALUES('one',NULL,NULL),('two','PAID','yes')");
            var p=sql(new Sql("orders",List.of("status"),false,List.of(new Filter("deleted","IS_NULL",null),new Filter("id","EQ",ref("order.id")))),new Expectation("$.rows[0].status","IS_NULL",null));
            validate(p);assertTrue(VerificationRules.sql(p.sql(),dialect).contains(" IS NULL AND "));
            var result=VerificationRuntime.query(connection,p,dialect,Map.of("order.id","one"));
            var recorded=VerificationRuntime.queryEvidence(p,new VerificationRuntime.ConnectionSettings(dialect,"localhost",3306,"shop","plain","user","never-record-this"),Map.of("order.id","one"));
            assertEquals(VerificationRules.sql(p.sql(),dialect),recorded.get("statement"));
            var parameters=(List<Map<String,Object>>)recorded.get("parameters");
            assertEquals(1,parameters.size());assertEquals(1,parameters.getFirst().get("index"));assertEquals("one",parameters.getFirst().get("value"));
            assertFalse(recorded.toString().contains("never-record-this"));
            assertTrue(matches(p.expect(),result,Map.of()));
            assertTrue(VerificationRuntime.observed(true,p,result,Map.of()).observation().actualPresent());
            assertFalse(matches(p.expect(),VerificationRuntime.query(connection,p,dialect,Map.of("order.id","absent")),Map.of()));
        }
    }
    @Test void redisEvidenceUsesResolvedKeyAndActualCommand() {
        var p=redis("TTL","$.value","GT",0);
        var recorded=VerificationRuntime.queryEvidence(p,new VerificationRuntime.ConnectionSettings("redis","localhost",6379,"0","plain",null,"private"),Map.of("order.id",42));
        assertEquals("TTL",recorded.get("command"));assertEquals("order:42",recorded.get("key"));assertFalse(recorded.containsKey("field"));
        assertFalse(recorded.toString().contains("private"));
    }
    @Test void missingPathNullAndWrongContainerAreDifferent() {
        var document=new HashMap<String,Object>();document.put("value",null);
        assertTrue(matches(new Expectation("$.value","IS_NULL",null),document,Map.of()));
        assertFalse(matches(new Expectation("$.value","NOT_EXISTS",null),document,Map.of()));
        assertFalse(matches(new Expectation("$.value","IS_NULL",null),Map.of(),Map.of()));
        assertTrue(matches(new Expectation("$.value","NOT_EXISTS",null),Map.of(),Map.of()));
        assertFalse(matches(new Expectation("$.value.status","NOT_EXISTS",null),Map.of("value","invalid object"),Map.of()));
    }
    @Test void scalarRedisCommandsCannotUseExistenceAsBusinessOracle() {
        assertThrows(IllegalArgumentException.class,()->validate(redis("EXISTS","$.value","EXISTS",null)));
        assertThrows(IllegalArgumentException.class,()->validate(redis("EXISTS","$.value","EQ",1)));
        assertThrows(IllegalArgumentException.class,()->validate(redis("TTL","$.value","EXISTS",null)));
        assertThrows(IllegalArgumentException.class,()->validate(redis("TTL","$.value.status","GT",0)));
        validate(redis("EXISTS","$.value","EQ",false));
        var ttl=redis("TTL","$.value","GT",0);validate(ttl);
        for(long value:List.of(-2L,-1L,0L))assertFalse(matches(ttl.expect(),Map.of("value",value),Map.of()));
        assertTrue(matches(ttl.expect(),Map.of("value",30L),Map.of()));
        assertTrue(matches(redis("TTL","$.value","LE",60).expect(),Map.of("value",30L),Map.of()));
        assertFalse(matches(redis("TTL","$.value","LE",60).expect(),Map.of("value",61L),Map.of()));
    }
    @Test void countAndSelectedColumnsCannotUseVacuousOrImpossiblePaths() {
        var count=new Sql("orders",List.of(),true,List.of(new Filter("id","EQ",ref("id"))));
        assertThrows(IllegalArgumentException.class,()->validate(sql(count,new Expectation("$.rows[0].count","EXISTS",null))));
        var fields=new Sql("orders",List.of("status"),false,count.where());
        assertThrows(IllegalArgumentException.class,()->validate(sql(fields,new Expectation("$.rows[0].password","EQ",lit("guess")))));
        assertThrows(IllegalArgumentException.class,()->validate(sql(fields,new Expectation("$.rows[0].status.nested","EQ",lit("guess")))));
    }
    @Test void generatedJsonCannotSmuggleSqlOrCoerceBooleanFields() {
        var json=new com.google.gson.GsonBuilder().serializeNulls().create().toJson(redis("GET","$.value.status","EQ","PAID"));
        VerificationJson.parse(json);
        assertThrows(IllegalArgumentException.class,()->VerificationJson.parse(json.replace("\"command\":\"GET\"","\"command\":\"GET\",\"script\":\"return redis.call('DEL',KEYS[1])\"")));
        assertThrows(IllegalArgumentException.class,()->VerificationJson.parse(json+" {}"));
        assertThrows(IllegalArgumentException.class,()->VerificationJson.parse(json.replace("\"timeoutMillis\":1000","\"timeoutMillis\":4294968296")));
        var p=sql(new Sql("orders",List.of("status"),false,List.of(new Filter("id","EQ",ref("id")))),new Expectation("$.rows[0].status","EQ",lit("PAID")));
        String query=new com.google.gson.Gson().toJson(p);
        assertThrows(IllegalArgumentException.class,()->VerificationJson.parse(query.replace("\"count\":false","\"count\":\"false\"")));
        assertThrows(IllegalArgumentException.class,()->VerificationJson.parse(query.replace("\"table\":\"orders\"","\"table\":\"orders\",\"query\":\"DELETE FROM orders\"")));
    }
    @Test void expectedContextTypeMustMatchRedisScalarSemantics() {
        var p=redis("TTL","$.value","LE",30);
        p=new VerificationPlan(p.kind(),p.connection(),p.description(),null,p.redis(),null,new Expectation("$.value","LE",ref("limit")),1000);
        var plan=p;
        assertThrows(IllegalArgumentException.class,()->variables(plan,Map.of("order.id","string","limit","string")));
        variables(plan,Map.of("order.id","string","limit","integer"));
    }
}
