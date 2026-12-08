package io.yuan.octopus.verification;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import java.util.*;
import static io.yuan.octopus.verification.VerificationPlan.*;
import static io.yuan.octopus.verification.VerificationRules.*;
import static org.junit.jupiter.api.Assertions.*;

class ResponseConsistencyTest {
    final Source source=new Source("repo","module","db");
    Value ref(String name) { return new Value("context",name); }
    VerificationPlan sql(boolean count,List<Filter> filters,String path,Value expected) {
        return new VerificationPlan("SQL",source,"API 与订单存储状态一致",new Sql("orders",count?List.of():List.of("status"),count,filters),null,null,new Expectation(path,"EQ",expected),1000);
    }
    List<Filter> identity() { return List.of(new Filter("id","EQ",ref("request.id"))); }
    VerificationPlan field() { return sql(false,identity(),"$.rows[0].status",new Value("response","api.status")); }

    @Test void countPassesButIndependentResponseComparisonDetectsWrongValueAndDuplicates() throws Exception {
        for(String dialect:List.of("mysql","postgresql"))try(var db=DriverManager.getConnection("jdbc:h2:mem:"+UUID.randomUUID()+";MODE="+(dialect.equals("mysql")?"MySQL":"PostgreSQL")+";DATABASE_TO_LOWER=TRUE")) {
            db.createStatement().execute("CREATE TABLE orders(id INT,status VARCHAR)");
            db.createStatement().execute("INSERT INTO orders VALUES(7,'runtime-value')");
            var plan=field(); validate(plan);
            var good=Map.<String,Object>of("request.id",7,"api.status","runtime-value");
            var bad=Map.<String,Object>of("request.id",7,"api.status","wrong-api-value");
            var data=VerificationRuntime.query(db,plan,dialect,good);
            assertTrue(matches(plan,data,good));assertFalse(matches(plan,data,bad));
            var count=sql(true,identity(),"$.rows[0].count",new Value("literal",1));validate(count);
            assertTrue(matches(count,VerificationRuntime.query(db,count,dialect,bad),bad),"The old existence oracle cannot detect API corruption");
            var observation=VerificationRuntime.observed(false,plan,data,bad).observation();
            assertEquals("wrong-api-value",observation.expected());assertEquals("runtime-value",observation.actual());
            db.createStatement().execute("INSERT INTO orders VALUES(7,'runtime-value')");
            var duplicate=VerificationRuntime.query(db,plan,dialect,good);
            assertFalse(matches(plan,duplicate,good));
            assertTrue(VerificationRuntime.observed(false,plan,duplicate,good).message().contains("observed 2"));
            assertFalse(matches(plan,Map.of("rows",List.of(),"rowCount",0),good));
            assertFalse(matches(plan,Map.of("rows",List.of(Map.of()),"rowCount",1),good));
        }
    }
    @Test void consistencyRejectsWeakOrTautologicalQueriesWithoutBreakingBusinessCounts() {
        var response=new Value("response","api.status");
        assertThrows(IllegalArgumentException.class,()->validate(sql(true,identity(),"$.rows[0].count",response)));
        assertThrows(IllegalArgumentException.class,()->validate(sql(false,identity(),"$.rowCount",response)));
        assertThrows(IllegalArgumentException.class,()->validate(sql(false,List.of(new Filter("status","EQ",ref("request.id"))),"$.rows[0].status",response)));
        assertThrows(IllegalArgumentException.class,()->validate(sql(false,List.of(new Filter("id","EQ",ref("api.status"))),"$.rows[0].status",response)));
        assertThrows(IllegalArgumentException.class,()->validate(sql(false,List.of(new Filter("id","EQ",new Value("literal",7))),"$.rows[0].status",response)));
        assertThrows(IllegalArgumentException.class,()->validate(sql(false,List.of(new Filter("id","EQ",response)),"$.rows[0].status",response)));
        validate(sql(true,identity(),"$.rows[0].count",new Value("literal",1)));
    }
    @Test void redisUsesResponseValuesAndPreservesTypeAndMissingValueSemantics() {
        var p=new VerificationPlan("REDIS",source,"缓存与 API 一致",null,new Redis("GET","order:",ref("request.id"),null),null,
                new Expectation("$.value.status","EQ",new Value("response","api.status")),1000);
        validate(p);variables(p,Map.of("request.id","integer","api.status","string"));
        assertTrue(matches(p,Map.of("value",Map.of("status","001")),Map.of("api.status","001")));
        assertFalse(matches(p,Map.of("value",Map.of("status",1)),Map.of("api.status","001")));
        assertFalse(matches(p,Map.of("value",Map.of()),Map.of("api.status","001")));
        assertThrows(IllegalArgumentException.class,()->matches(p,Map.of("value",Map.of("status","001")),Map.of()));
        for(String command:List.of("TTL","EXISTS"))assertThrows(IllegalArgumentException.class,()->validate(new VerificationPlan("REDIS",source,"不能冒充一致性",null,
                new Redis(command,"order:",ref("request.id"),null),null,new Expectation("$.value","EQ",new Value("response","api.status")),1000)));
    }
}
