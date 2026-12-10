package io.yuan.octopus.verification;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class VerificationRetryTest {
    final VerificationBatchTest fixture=new VerificationBatchTest();
    final Gson json=new GsonBuilder().serializeNulls().create();
    static final String REDIS="""
        {"reads":[{"id":"cache","kind":"REDIS","connection":{"repositoryKey":"repo","modulePath":"shop","connectionId":"redis"},"sql":null,
        "redis":{"command":"GET","keyPrefix":"order:","key":{"source":"context","value":"id"},"field":null}}],
        "expected":{"$json":{"read":"cache","path":"$.value"}},"arrays":[],"times":[],"timeoutMillis":1000}
        """;
    ResponseVerification.Plan full(String source, VerificationRetry retry) {
        var p=ResponseVerification.parse(source);
        return new ResponseVerification.Plan(p.reads(),p.expected(),p.arrays(),p.times(),p.timeoutMillis(),retry);
    }
    @Test void legacyScalarSqlAndRedisMismatchReadOnlyOnceEvenWithLongTimeout() {
        for(var p:List.of(fixture.sql("status"),fixture.redis("status","GET",null,"request.id"))) {
            var reads=new AtomicInteger();var evidence=new ArrayList<Map<String,Object>>();
            var result=VerificationRuntime.observeBatch(List.of(p),fixture.settings,fixture.context,evidence::add,()->{
                reads.incrementAndGet();var wrong=Map.of("rows",List.of(Map.of("status","WRONG")),"value",Map.of("status","WRONG"));
                return new VerificationRuntime.Read(wrong,wrong);
            });
            assertFalse(result.success());assertEquals("VERIFY_MISMATCH",result.code());assertEquals(1,reads.get());assertEquals(1,evidence.size());
        }
    }
    @Test void explicitScalarRetryCanObserveAsyncCompletionAndStopEarly() {
        var reads=new AtomicInteger();var p=fixture.retry(fixture.sql("status"));
        var result=VerificationRuntime.observeBatch(List.of(p),fixture.settings,fixture.context,ignored->{},()->{
            var rows=Map.of("rows",List.of(Map.of("status",reads.incrementAndGet()==1?"PENDING":"PAID")));
            return new VerificationRuntime.Read(rows,rows);
        });
        assertTrue(result.success());assertEquals(2,reads.get());
        assertFalse(VerificationBatch.compatible(p,fixture.sql("status")),"Different observation policies cannot share reads");
        assertEquals(p.retry(),VerificationBatch.query(List.of(p)).retry());
    }
    @Test void fullSqlReadsEachTableOnceAndFullRedisReadsOnceWhenMismatchIsImmediate() throws Exception {
        var reads=new AtomicInteger();
        var sql=ResponseVerificationRuntime.observe(full(ResponseVerificationTest.PLAN,null),Map.of("data","wrong"),(read,round)->{
            assertEquals(1,round);reads.incrementAndGet();return Map.of("rows",List.of(),"rowCount",0);
        });
        assertFalse(sql.success());assertEquals(2,reads.get());
        reads.set(0);
        var redis=ResponseVerificationRuntime.observe(full(REDIS,null),Map.of("status","PAID"),(read,round)->{
            assertEquals(1,round);reads.incrementAndGet();return Map.of("value",Map.of("status","PENDING"));
        });
        assertFalse(redis.success());assertEquals(1,reads.get());
    }
    @Test void explicitFullRetryStopsAtCountAndOnSuccessWithoutAccumulatingSnapshots() throws Exception {
        var p=full(REDIS,new VerificationRetry(3,100,"缓存异步刷新"));var rounds=new ArrayList<Integer>();
        var fail=ResponseVerificationRuntime.observe(p,Map.of("a",1,"b",2),(read,round)->{
            rounds.add(round);return Map.of("value",round%2==0?Map.of("a",0,"b",2):Map.of("a",1,"b",0));
        });
        assertFalse(fail.success());assertEquals(List.of(1,2,3),rounds);
        rounds.clear();
        var success=ResponseVerificationRuntime.observe(p,Map.of("a",1,"b",2),(read,round)->{
            rounds.add(round);return Map.of("value",Map.of("a",1,"b",round==1?0:2));
        });
        assertTrue(success.success());assertEquals(List.of(1,2),rounds);
    }
    @Test void deadlineAndInterruptionPreventFurtherReads() throws Exception {
        var p=full(REDIS,new VerificationRetry(100,100,"缓存异步刷新"));var reads=new AtomicInteger();
        var result=ResponseVerificationRuntime.observe(p,Map.of("status","PAID"),(read,round)->{
            reads.incrementAndGet();Thread.sleep(1050);return Map.of("value",Map.of("status","PENDING"));
        });
        assertFalse(result.success());assertEquals(1,reads.get());
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class,()->VerificationRetry.awaitNext(p.retry(),1,System.nanoTime()+2_000_000_000L));
        } finally {Thread.interrupted();}
    }
    @Test void absentAndNullRetryStaySingleAndMalformedPoliciesAreRejected() {
        assertNull(ResponseVerification.parse(REDIS).retry());
        assertNull(ResponseVerification.parse(REDIS.replace("\"timeoutMillis\":1000","\"timeoutMillis\":1000,\"retry\":null")).retry());
        for(String retry:List.of("{}","true","{\"maxAttempts\":3,\"intervalMillis\":100}",
                "{\"maxAttempts\":\"3\",\"intervalMillis\":100,\"reason\":\"async\"}",
                "{\"maxAttempts\":3.5,\"intervalMillis\":100,\"reason\":\"async\"}",
                "{\"maxAttempts\":101,\"intervalMillis\":100,\"reason\":\"async\"}",
                "{\"maxAttempts\":3,\"intervalMillis\":100,\"reason\":\"\"}",
                "{\"maxAttempts\":3,\"intervalMillis\":1000,\"reason\":\"async\"}",
                "{\"maxAttempts\":4294967299,\"intervalMillis\":100,\"reason\":\"async\"}")) {
            assertThrows(IllegalArgumentException.class,()->ResponseVerification.parse(REDIS.replace("\"timeoutMillis\":1000","\"timeoutMillis\":1000,\"retry\":"+retry)));
            var scalar=json.toJsonTree(fixture.sql("status")).getAsJsonObject();scalar.add("retry",JsonParser.parseString(retry));
            assertThrows(IllegalArgumentException.class,()->VerificationJson.parse(scalar.toString()));
        }
    }
}
