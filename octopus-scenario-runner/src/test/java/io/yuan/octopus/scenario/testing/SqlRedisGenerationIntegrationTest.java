package io.yuan.octopus.scenario.testing;

import com.sun.net.httpserver.HttpServer;
import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import redis.clients.jedis.Jedis;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Native generation -> design -> IR -> JMeter -> real disposable MySQL/Redis. Model responses are fixed. */
@EnabledIfEnvironmentVariable(named="OCTOPUS_SQL_REDIS_FIXTURES",matches="true")
class SqlRedisGenerationIntegrationTest {
    @TempDir Path directory;
    HttpServer http;
    String id="eval_"+UUID.randomUUID().toString().replace("-","");
    static final String PASSWORD="disposable_evaluation_reader_only";
    int sqlPort=Integer.parseInt(System.getenv("OCTOPUS_DATASTORE_MYSQL_PORT"));
    int redisPort=Integer.parseInt(System.getenv("OCTOPUS_DATASTORE_REDIS_PORT"));
    String fault="NONE";
    Connection database(String user,String password) throws Exception {
        assertNotEquals(3306,sqlPort,"Use the disposable fixture port");
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:"+sqlPort+"/verification?sslMode=DISABLED&allowPublicKeyRetrieval=true",user,password);
    }
    @BeforeEach void setup() throws Exception {
        assertNotEquals(6379,redisPort,"Use the disposable fixture port");
        try(var db=database("root","");var stmt=db.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS orders(id VARCHAR(100), status VARCHAR(20))");
            stmt.execute("CREATE USER IF NOT EXISTS 'evaluation_reader'@'%' IDENTIFIED BY '"+PASSWORD+"'");
            stmt.execute("GRANT SELECT ON verification.* TO 'evaluation_reader'@'%'");
            try(var insert=db.prepareStatement("INSERT INTO orders VALUES(?,?)")) {
                insert.setString(1,id);insert.setString(2,"PENDING");insert.executeUpdate();
                insert.setString(1,id+"_other");insert.setString(2,"PAID");insert.executeUpdate();
            }
        }
        try(var ignored=database("evaluation_reader",PASSWORD)) {}
        try(var cache=new Jedis("127.0.0.1",redisPort)){cache.set("order:"+id,"{\"status\":\"PENDING\"}");}
        http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/pay",exchange->{
            try {
                if(!fault.equals("SQL_NOT_WRITTEN"))try(var db=database("root","");var statement=db.prepareStatement("UPDATE orders SET status='PAID' WHERE id=?")) {statement.setString(1,id);statement.executeUpdate();}
                if(fault.equals("DUPLICATE"))try(var db=database("root","");var statement=db.prepareStatement("INSERT INTO orders VALUES(?,'PAID')")){statement.setString(1,id);statement.executeUpdate();}
                try(var cache=new Jedis("127.0.0.1",redisPort)) {
                    if(fault.equals("CACHE_MISSING"))cache.del("order:"+id);
                    else if(!fault.equals("CACHE_STALE")) {
                        cache.set("order:"+id,"{\"status\":\"PAID\"}");
                        if(!fault.equals("NO_EXPIRY"))cache.expire("order:"+id,120);
                    }
                }
                byte[] body=canonical(Map.of("success",true,"orderId",id)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
            } catch(Exception e){exchange.sendResponseHeaders(500,-1);} finally {exchange.close();}
        });http.start();
    }
    @AfterEach void cleanup() throws Exception {
        if(http!=null)http.stop(0);
        try(var cache=new Jedis("127.0.0.1",redisPort)){cache.del("order:"+id,"orderhash:"+id);}
        try(var db=database("root","");var delete=db.prepareStatement("DELETE FROM orders WHERE id=? OR id=?")){delete.setString(1,id);delete.setString(2,id+"_other");delete.executeUpdate();}
    }
    VerificationPlan generated(VerificationPlan intended) {
        var contexts=mock(ProjectContextService.class);var model=mock(FlowModelClient.class);
        var kind=intended.kind().equals("SQL")?"mysql":"redis";
        var definition=new ProjectContextService.Definition("测试订单","支付后必须持久化并缓存 PAID；缓存 120 秒过期","",
                List.of(new ProjectContextService.Connection(intended.connection().connectionId(),"订单验证",kind,"not-sent-to-model",12345,"verification","orders(id,status); order:{order.id} JSON status; TTL <= 120 秒")));
        when(contexts.get("repo","module","fixture")).thenReturn(new ProjectContextService.Resolved(null,definition,Map.of(),false,true));
        when(model.verification(anyString(),anyMap())).thenReturn(new FlowModelClient.Response(canonical(new VerificationController.Draft(intended,List.of(),List.of())),"fixed-datastore-fixture"));
        var result=new VerificationController(contexts,model).suggest(new VerificationController.Request(intended.connection(),"fixture",intended.description(),Map.of("order.id","string"),"fixture"));
        verify(contexts,never()).runtimeConnection(any(),any(),any());
        assertNotNull(result.plan());return result.plan();
    }
    VerificationPlan count() {
        var p=DatastoreDesignTest.plan("SQL","order.id");
        return new VerificationPlan("SQL",p.connection(),"本次订单恰好一条",new VerificationPlan.Sql("orders",List.of(),true,p.sql().where()),null,null,
                new VerificationPlan.Expectation("$.rows[0].count","EQ",new VerificationPlan.Value("literal",1)),1000);
    }
    VerificationPlan ttl() {
        var p=DatastoreDesignTest.plan("REDIS","order.id");
        return new VerificationPlan("REDIS",p.connection(),"缓存必须有有效过期",null,new VerificationPlan.Redis("TTL","order:",p.redis().key(),null),null,
                new VerificationPlan.Expectation("$.value","GT",new VerificationPlan.Value("literal",0)),1000);
    }
    JmeterProcessExecutor.Result execute(String name,boolean wrongCredential,VerificationPlan... plans) throws Exception {
        Path runDirectory=directory.resolve(name);
        assertFalse(Files.exists(runDirectory),"Each experiment must have fresh JMeter evidence");
        var flow=DatastoreDesignTest.flow(Arrays.stream(plans).map(this::generated).toList());
        var ir=DatastoreDesignTest.compile(flow);var registry=new CapabilityRegistry();
        var profile=new ExecutionProfile(Map.of("shop.orders",new Target("http://127.0.0.1:"+http.getAddress().getPort())),Map.of(),Map.of(),"fixture");
        var compilation=new JmxCompiler(new IrValidator(registry),registry).compile(ir,profile);
        Map<String,VerificationRuntime.ConnectionSettings> connections=new HashMap<>();
        for(var p:plans)connections.put(DatastoreChecks.key(p.connection()),p.kind().equals("SQL")
                ?new VerificationRuntime.ConnectionSettings("mysql","127.0.0.1",sqlPort,"verification","plain","evaluation_reader",wrongCredential?"incorrect":PASSWORD)
                :new VerificationRuntime.ConnectionSettings("redis","127.0.0.1",redisPort,"0","plain","",""));
        var result=new JmeterProcessExecutor().execute(Path.of(System.getenv("JMETER_HOME")),runDirectory,compilation,profile,40,new AtomicBoolean(),connections);
        assertFalse(Files.exists(runDirectory.resolve("connections.json")));
        assertEquals(1,result.samples().stream().filter(s->s.label().equals("step:pay")).count());
        assertTrue(result.samples().stream().anyMatch(s->s.label().equals("step:pay") && s.responseCode().equals("200")));
        try(var files=Files.walk(runDirectory)){for(var file:files.filter(Files::isRegularFile).toList())assertFalse(Files.readString(file).contains(PASSWORD),"Credential leaked to "+file.getFileName());}
        String evidence=System.getenv("OCTOPUS_DATASTORE_EVIDENCE_DIR");
        if(evidence!=null) {
            Files.createDirectories(Path.of(evidence,name));
            Files.writeString(Path.of(evidence,name+".json"),canonical(Map.of("model","FIXED_RESPONSE","plans",plans,"ir",ir,"result",result)));
            try(var files=Files.list(runDirectory)){for(var file:files.filter(Files::isRegularFile).toList())Files.copy(file,Path.of(evidence,name,file.getFileName().toString()));}
        }
        return result;
    }
    @Test void generatedQueriesVerifyRealSqlRedisAndTtlAfterHttp() throws Exception {
        var result=execute("reference",false,count(),DatastoreDesignTest.plan("SQL","order.id"),DatastoreDesignTest.plan("REDIS","order.id"),ttl());
        assertEquals("PASS",result.verdict());
        assertEquals(4,result.samples().stream().filter(s->s.label().startsWith("verify:")).count());
    }
    @Test void sqlWrongEntityCannotHideMissingWriteBehindHttpSuccess() throws Exception {
        fault="SQL_NOT_WRITTEN";assertEquals("FAIL",execute("sql-not-written",false,DatastoreDesignTest.plan("SQL","order.id")).verdict());
    }
    @Test void staleRedisCannotHideBehindSuccessfulSql() throws Exception {
        fault="CACHE_STALE";assertEquals("FAIL",execute("stale-cache",false,DatastoreDesignTest.plan("SQL","order.id"),DatastoreDesignTest.plan("REDIS","order.id")).verdict());
    }
    @Test void duplicateRowsFailTheCountOracle() throws Exception {
        fault="DUPLICATE";assertEquals("FAIL",execute("duplicate",false,count()).verdict());
    }
    @Test void missingExpiryAndMissingKeyFailTtl() throws Exception {
        fault="NO_EXPIRY";assertEquals("FAIL",execute("ttl-no-expiry",false,ttl()).verdict());
        fault="CACHE_MISSING";assertEquals("FAIL",execute("ttl-missing",false,ttl()).verdict());
    }
    @Test void connectionFailureIsInconclusiveAndNeverBusinessPass() throws Exception {
        assertEquals("INCONCLUSIVE",execute("bad-credentials",true,DatastoreDesignTest.plan("SQL","order.id")).verdict());
    }
    @Test void redisHashBooleanAndMissingFieldUseDistinctSemantics() throws Exception {
        try(var cache=new Jedis("127.0.0.1",redisPort)){cache.hset("orderhash:"+id,"payload","{\"status\":\"PAID\"}");}
        var p=DatastoreDesignTest.plan("REDIS","order.id");
        var hash=new VerificationPlan("REDIS",p.connection(),"Hash 中的订单状态",null,
                new VerificationPlan.Redis("HGET","orderhash:",p.redis().key(),"payload"),null,p.expect(),1000);
        var exists=new VerificationPlan("REDIS",p.connection(),"本次订单缓存存在",null,
                new VerificationPlan.Redis("EXISTS","order:",p.redis().key(),null),null,
                new VerificationPlan.Expectation("$.value","EQ",new VerificationPlan.Value("literal",true)),1000);
        var missing=new VerificationPlan("REDIS",p.connection(),"缺失的 Hash 字段返回 null",null,
                new VerificationPlan.Redis("HGET","orderhash:",p.redis().key(),"absent"),null,
                new VerificationPlan.Expectation("$.value","IS_NULL",null),1000);
        assertEquals("PASS",execute("redis-hash-semantics",false,hash,exists,missing).verdict());
    }
    @Test void weakSqlCanPassWrongEntityWhileBoundBusinessQueryDetectsIt() throws Exception {
        fault="SQL_NOT_WRITTEN";
        var strong=DatastoreDesignTest.plan("SQL","order.id");
        var weak=new VerificationPlan("SQL",strong.connection(),"仅查询任意 PAID 订单的弱对照",
                new VerificationPlan.Sql("orders",List.of("status"),false,List.of(new VerificationPlan.Filter("status","EQ",new VerificationPlan.Value("literal","PAID")))),null,null,strong.expect(),1000);
        assertEquals("PASS",execute("weak-sql-wrong-entity",false,weak).verdict());
        assertEquals("FAIL",execute("strong-sql-wrong-entity",false,strong).verdict());
    }
}
