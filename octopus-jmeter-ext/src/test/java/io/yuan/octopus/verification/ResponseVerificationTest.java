package io.yuan.octopus.verification;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.sql.DriverManager;
import static org.junit.jupiter.api.Assertions.*;
import static io.yuan.octopus.verification.ResponseVerification.*;

class ResponseVerificationTest {
    static final String PLAN="""
        {"reads":[{"id":"orders","kind":"SQL","connection":{"repositoryKey":"repo","modulePath":"shop","connectionId":"db"},
          "sql":{"table":"orders","columns":["id","note","created_at"],"count":false,"where":[{"column":"tenant_id","operator":"EQ","value":{"source":"context","value":"tenant"}}]},"redis":null},
          {"id":"items","kind":"SQL","connection":{"repositoryKey":"repo","modulePath":"shop","connectionId":"db"},
          "sql":{"table":"items","columns":["id","order_id","amount"],"count":false,"where":[{"column":"tenant_id","operator":"EQ","value":{"source":"context","value":"tenant"}}]},"redis":null}],
         "expected":{"data":{"$rows":{"read":"orders","fields":{"id":{"$column":"id"},"note":{"$column":"note"},"createdAt":{"$column":"created_at"},
            "items":{"$rows":{"read":"items","match":{"order_id":"id"},"fields":{"id":{"$column":"id"},"amount":{"$column":"amount"}}}}}}}},
         "arrays":[{"path":"$.data","keys":["id"],"ordered":false},{"path":"$.data[*].items","keys":["id"],"ordered":false}],
         "times":[{"path":"$.data[*].createdAt","kind":"local_datetime","precision":"NANOS","zone":null}],"timeoutMillis":1000}
        """;
    Object json(String text) {return new com.google.gson.GsonBuilder().setObjectToNumberStrategy(com.google.gson.ToNumberPolicy.BIG_DECIMAL).create().fromJson(text,Object.class);}
    Object expected() {return json("""
        {"data":[{"id":1,"note":null,"createdAt":"2026-12-07T12:30:01.123456","items":[{"id":10,"amount":42},{"id":11,"amount":0}]},
        {"id":2,"note":"hello","createdAt":"2026-12-07T12:00","items":[]}]}
        """);}
    @Test void jdbcTemporalNullableColumnsAndMultiParentRowsAssembleWithoutExtraQueries() throws Exception {
        var p=parse(PLAN);
        try(var c=DriverManager.getConnection("jdbc:h2:mem:full_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE")) {
            c.createStatement().execute("CREATE TABLE orders(id INT,tenant_id INT,note VARCHAR,created_at TIMESTAMP(6))");
            c.createStatement().execute("CREATE TABLE items(id INT,tenant_id INT,order_id INT,amount DECIMAL)");
            c.createStatement().execute("INSERT INTO orders VALUES(1,7,NULL,'2026-12-07 12:30:01.123456'),(2,7,'hello','2026-12-07 12:00:00'),(3,8,'other tenant',NULL)");
            c.createStatement().execute("INSERT INTO items VALUES(10,7,1,42),(11,7,1,0),(12,8,3,99)");
            var docs=new HashMap<String,Object>();
            for(var read:p.reads())docs.put(read.id(),VerificationRuntime.query(c,read.query(),"mysql",Map.of("tenant",7)));
            assertTrue(compare(p,assemble(p,docs),expected()).isEmpty());
            assertEquals(2,((List<?>)((Map<?,?>)docs.get("orders")).get("rows")).size());
        }
    }
    @Test void nullMissingExtraAndWrongScalarTypeAreDistinct() {
        var p=parse(PLAN);String raw=new com.google.gson.GsonBuilder().serializeNulls().create().toJson(expected());
        assertTrue(compare(p,expected(),json(raw)).isEmpty());
        for(var change:List.of(raw.replace("\"note\":null,",""),raw.replace("\"note\":null","\"note\":\"\""),raw.replace("\"amount\":42","\"amount\":\"42\""),raw.replace("\"note\":null","\"note\":null,\"extra\":1")))assertFalse(compare(p,expected(),json(change)).isEmpty());
        assertEquals("MISSING_FIELD",compare(p,expected(),json(raw.replace("\"note\":null,",""))).getFirst().reason());
    }
    @Test void arrayIdentityCatchesOmissionsExtrasDuplicatesAndIgnoresUnspecifiedOrder() {
        var p=parse(PLAN);String raw=new com.google.gson.GsonBuilder().serializeNulls().create().toJson(expected());
        String items="{\"id\":10,\"amount\":42},{\"id\":11,\"amount\":0}";
        assertTrue(compare(p,expected(),json(raw.replace(items,"{\"id\":11,\"amount\":0},{\"id\":10,\"amount\":42}"))).isEmpty());
        assertEquals("MISSING_ITEM",compare(p,expected(),json(raw.replace(items,"{\"id\":10,\"amount\":42}"))).getFirst().reason());
        assertTrue(compare(p,expected(),json(raw.replace(items,items+",{\"id\":10,\"amount\":42}"))).stream().anyMatch(d->d.reason().equals("DUPLICATE_IDENTITY")));
        assertTrue(compare(p,expected(),json(raw.replace(items,items+",{\"id\":12,\"amount\":42}"))).stream().anyMatch(d->d.reason().equals("EXTRA_ITEM")));
    }
    @Test void timePrecisionIsExplicitAndNoImplicitTimezoneOrNumberCoercion() {
        var p=parse(PLAN);String raw=new com.google.gson.GsonBuilder().serializeNulls().create().toJson(expected());
        assertTrue(compare(p,expected(),json(raw.replace("12:00\"","12:00:00.000000\""))).isEmpty());
        assertFalse(compare(p,expected(),json(raw.replace("123456","123457"))).isEmpty());
        assertFalse(compare(p,expected(),json(raw.replace("12:00\"","12:00:00Z\""))).isEmpty());
        var instant=new Plan(p.reads(),p.expected(),p.arrays(),List.of(new TimeRule("$","instant","NANOS",null)),1000);
        assertTrue(compare(instant,"2026-12-07T12:00:00+08:00","2026-12-07T04:00:00Z").isEmpty());
        assertThrows(java.time.DateTimeException.class,()->compare(instant,"2026-12-07T12:00:00","2026-12-07T04:00:00Z"));
        var micros=new Plan(p.reads(),p.expected(),p.arrays(),List.of(new TimeRule("$","local_datetime","MICROS",null)),1000);
        assertEquals("TIME_PRECISION",compare(micros,"2026-12-07T12:00:00.123456","2026-12-07T12:00:00.123456001").getFirst().reason());
    }
    @Test void noRawSqlScriptsResponseFiltersOrUnmappedColumns() {
        for(var text:List.of(PLAN.replace("\"count\":false","\"count\":false,\"query\":\"DELETE FROM orders\""),PLAN.replace("\"source\":\"context\"","\"source\":\"response\""),PLAN.replace("\"$column\":\"note\"","\"$column\":\"unknown\""),PLAN.replace("\"timeoutMillis\":1000","\"timeoutMillis\":4294968296")))assertThrows(RuntimeException.class,()->parse(text));
    }
    @Test void fullRedisJsonRetainsNullAndArrays() {
        var p=parse("""
            {"reads":[{"id":"cache","kind":"REDIS","connection":{"repositoryKey":"repo","modulePath":"shop","connectionId":"redis"},"sql":null,
             "redis":{"command":"GET","keyPrefix":"order:","key":{"source":"context","value":"id"},"field":null}}],
             "expected":{"$json":{"read":"cache","path":"$.value"}},"arrays":[{"path":"$.items","keys":["id"],"ordered":false}],"times":[],"timeoutMillis":1000}
            """);
        var value=json("{\"note\":null,\"items\":[{\"id\":1}]}");assertTrue(compare(p,assemble(p,Map.of("cache",Map.of("value",value))),value).isEmpty());
        assertFalse(compare(p,value,json("{\"items\":[]}")).isEmpty());
    }
    @Test void missingArrayRulesCannotSilentlyPassEmptyArrays() {
        var p=parse(PLAN.replace("{\"path\":\"$.data[*].items\",\"keys\":[\"id\"],\"ordered\":false}","{\"path\":\"$.unused\",\"keys\":[\"id\"],\"ordered\":false}"));
        assertThrows(IllegalArgumentException.class,()->compare(p,expected(),expected()));
    }
}
