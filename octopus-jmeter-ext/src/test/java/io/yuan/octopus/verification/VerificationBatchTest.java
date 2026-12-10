package io.yuan.octopus.verification;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.sql.DriverManager;
import static io.yuan.octopus.verification.VerificationPlan.*;
import static org.junit.jupiter.api.Assertions.*;

class VerificationBatchTest {
    final Source source=new Source("repo","module","db");
    final VerificationRuntime.ConnectionSettings settings=new VerificationRuntime.ConnectionSettings("mysql","localhost",3306,"test","plain",null,null);
    final Map<String,Object> context=Map.of("request.id",7,"api.status","PAID","api.amount",42);
    VerificationPlan sql(String column) {
        return new VerificationPlan("SQL",source,"compare "+column,new Sql("orders",List.of(column),false,
                List.of(new Filter("id","EQ",new Value("context","request.id")))),null,null,
                new Expectation("$.rows[0]."+column,"EQ",new Value("response","api."+column)),1000);
    }
    VerificationPlan redis(String field,String command,String hashField,String key) {
        return new VerificationPlan("REDIS",source,"compare "+field,null,new Redis(command,"order:",new Value("context",key),hashField),null,
                new Expectation("$.value."+field,"EQ",new Value("response","api."+field)),1000);
    }
    VerificationPlan retry(VerificationPlan p) {
        return new VerificationPlan(p.kind(),p.connection(),p.description(),p.sql(),p.redis(),p.kafka(),p.expect(),p.timeoutMillis(),new VerificationRetry(3,100,"等待异步落库"));
    }
    @Test void oneSqlReadFetchesBothColumnsAndPreservesBothOracles() throws Exception {
        var plans=List.of(sql("status"),sql("amount"));var merged=VerificationBatch.query(plans);
        assertEquals(List.of("status","amount"),merged.sql().columns());
        assertEquals(List.of(List.of(0,1)),VerificationBatch.groups(plans));
        try(var db=DriverManager.getConnection("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE")) {
            db.createStatement().execute("CREATE TABLE orders(id INT,status VARCHAR,amount INT)");
            db.createStatement().execute("INSERT INTO orders VALUES(7,'PAID',42)");
            var reads=new AtomicInteger();var evidence=new ArrayList<Map<String,Object>>();
            var result=VerificationRuntime.observeBatch(plans,settings,context,evidence::add,()->{
                reads.incrementAndGet();var rows=VerificationRuntime.query(db,merged,"mysql",context);return new VerificationRuntime.Read(rows,rows);
            });
            assertTrue(result.success());assertEquals(1,reads.get());assertEquals(2,result.outcomes().size());
            assertEquals("PAID",result.outcomes().get(0).observation().actual());assertEquals(42,result.outcomes().get(1).observation().actual());
            var query=(Map<?,?>)evidence.getFirst().get("query");
            assertEquals("SELECT `status`, `amount` FROM `orders` WHERE `id` = ? LIMIT 101",query.get("statement"));
            assertEquals(2,query.get("comparisonCount"));
            assertEquals(1,((List<?>)query.get("parameters")).size());
            assertEquals(List.of("status"),plans.getFirst().sql().columns(),"Reviewed plans are not mutated");
        }
    }
    @Test void redisJsonFieldsShareOneReadButDifferentKeysCommandsAndHashFieldsDoNot() {
        var a=redis("status","GET",null,"request.id");var b=redis("amount","GET",null,"request.id");
        assertEquals(List.of(List.of(0,1)),VerificationBatch.groups(List.of(a,b)));
        assertEquals(3,VerificationBatch.groups(List.of(a,redis("amount","GET",null,"other.id"),redis("amount","HGET","payload","request.id"))).size());
        assertEquals(2,VerificationBatch.groups(List.of(redis("status","HGET","a","request.id"),redis("amount","HGET","b","request.id"))).size());
        var reads=new AtomicInteger();var evidence=new ArrayList<Map<String,Object>>();
        var result=VerificationRuntime.observeBatch(List.of(a,b),new VerificationRuntime.ConnectionSettings("redis","localhost",6379,"0","plain",null,null),context,evidence::add,()->{
            reads.incrementAndGet();return new VerificationRuntime.Read(Map.of("value",Map.of("status","PAID","amount",42)),"{\"status\":\"PAID\",\"amount\":42}");
        });
        assertTrue(result.success());assertEquals(1,reads.get());assertEquals(2,result.outcomes().size());
        assertEquals("GET",((Map<?,?>)evidence.getFirst().get("query")).get("command"));
    }
    @Test void pollingRequiresAllFieldsInTheSameSnapshotAndRetainsPerFieldFailure() {
        var reads=new AtomicInteger();var evidence=new ArrayList<Map<String,Object>>();
        var result=VerificationRuntime.observeBatch(List.of(retry(sql("status")),retry(sql("amount"))),settings,context,evidence::add,()->{
            boolean even=reads.incrementAndGet()%2==0;
            Object row=Map.of("rows",List.of(Map.of("status",even?"WRONG":"PAID","amount",even?42:0)),"rowCount",1);
            return new VerificationRuntime.Read(row,row);
        });
        assertFalse(result.success());assertEquals("VERIFY_MISMATCH",result.code());assertEquals(3,reads.get());
        assertEquals(1,result.outcomes().stream().filter(VerificationRuntime.Outcome::success).count());
        assertEquals(reads.get(),evidence.size(),"One network observation per poll, not per field");
    }
    @Test void queryFailureCannotReuseAnEarlierPassingField() {
        var reads=new AtomicInteger();
        var result=VerificationRuntime.observeBatch(List.of(retry(sql("status")),retry(sql("amount"))),settings,context,ignored->{},()->{
            if(reads.incrementAndGet()>1)throw new java.io.IOException("test-only failure");
            var row=Map.of("rows",List.of(Map.of("status","PAID","amount",0)),"rowCount",1);return new VerificationRuntime.Read(row,row);
        });
        assertFalse(result.success());assertEquals("VERIFY_ERROR",result.code());
        assertTrue(result.outcomes().stream().allMatch(o->"VERIFY_ERROR".equals(o.code()) && o.observation()==null));
    }
    @Test void differentSqlPredicatesAndWaitWindowsCannotBeMerged() {
        var a=sql("status");
        var different=new VerificationPlan(a.kind(),a.connection(),a.description(),new Sql("orders",List.of("status"),false,
                List.of(new Filter("id","EQ",new Value("context","other.id")))),null,null,a.expect(),1000);
        var slower=new VerificationPlan(a.kind(),a.connection(),a.description(),a.sql(),null,null,a.expect(),2000);
        assertEquals(3,VerificationBatch.groups(List.of(a,different,slower)).size());
        assertThrows(IllegalArgumentException.class,()->VerificationBatch.query(List.of(a,different)));
    }
    @Test void legacySuccessiveStateChecksKeepTheirOwnWaitWindows() {
        var a=sql("status");
        var paid=new VerificationPlan(a.kind(),a.connection(),"first state",a.sql(),null,null,new Expectation("$.rows[0].status","EQ",new Value("literal","PAID")),1000);
        var shipped=new VerificationPlan(a.kind(),a.connection(),"later state",a.sql(),null,null,new Expectation("$.rows[0].status","EQ",new Value("literal","SHIPPED")),1000);
        assertEquals(List.of(List.of(0),List.of(1)),VerificationBatch.groups(List.of(paid,shipped)));
        assertThrows(IllegalArgumentException.class,()->VerificationBatch.query(List.of(paid,shipped)));
        assertEquals(List.of(List.of(0),List.of(1),List.of(2)),VerificationBatch.groups(List.of(a,paid,sql("amount"))),"An independent state wait is a batching boundary");
    }
}
