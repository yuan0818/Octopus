package io.yuan.octopus.scenario.testing;

import com.sun.net.httpserver.HttpServer;
import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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

/** Real model once per task; freeze all candidates before paired, isolated native JMeter execution. */
@EnabledIfEnvironmentVariable(named="OCTOPUS_DATASTORE_LIVE",matches="true")
class DatastoreLiveEvaluationTest {
    record Task(String id,String kind,String goal,String structure,String oracle,boolean abstain,List<String> faults) {}
    record Corpus(String version,int attemptsPerTask,List<Task> cases) {}
    static final String PASSWORD="disposable_live_reader";
    final int sqlPort=Integer.parseInt(System.getenv("OCTOPUS_DATASTORE_MYSQL_PORT"));
    final int redisPort=Integer.parseInt(System.getenv("OCTOPUS_DATASTORE_REDIS_PORT"));
    final Path out=Path.of(System.getenv("OCTOPUS_LIVE_OUTPUT"));
    final String model=System.getenv("OCTOPUS_LIVE_MODEL");
    final Map<String,VerificationController.Suggestion> candidates=new LinkedHashMap<>();
    String id="live_"+UUID.randomUUID().toString().replace("-","");
    volatile String fault="REFERENCE";
    HttpServer http;
    Connection database(String user,String password) throws Exception {
        assertNotEquals(3306,sqlPort);assertNotEquals(6379,redisPort);
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:"+sqlPort+"/verification?sslMode=DISABLED&allowPublicKeyRetrieval=true",user,password);
    }
    void write(Path path,Object value) throws Exception {Files.createDirectories(path.getParent());Files.writeString(path,canonical(value));}
    void initialize() throws Exception {
        try(var db=database("root","");var statement=db.createStatement()) {
            statement.execute("CREATE TABLE orders(id VARCHAR(100),tenant_id INTEGER,status VARCHAR(20),amount DECIMAL(12,2),deleted_at VARCHAR(30))");
            statement.execute("CREATE USER 'live_reader'@'%' IDENTIFIED BY '"+PASSWORD+"'");statement.execute("GRANT SELECT ON verification.* TO 'live_reader'@'%'");
        }
        try(var ignored=database("live_reader",PASSWORD)) {}
        http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/pay",exchange->{
            try {
                apply(fault);
                byte[] body=canonical(Map.of("success",true,"orderId",id)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
            } catch(Exception e){exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}
        });http.start();
    }
    /** Deterministic target variants; this code and its state never enter the model packet. */
    void apply(String variant) throws Exception {
        try(var db=database("root","");var statement=db.createStatement()) {
            statement.executeUpdate("DELETE FROM orders");
            try(var insert=db.prepareStatement("INSERT INTO orders VALUES(?,?,?,?,?)")) {
                for(int n=0;n<3+(variant.equals("SQL_DUPLICATE")?1:0);n++) {
                    if(n==0 && Set.of("SQL_MISSING","SQL_WRONG_TENANT").contains(variant))continue;
                    insert.setString(1,n==2?id+"_other":id);insert.setInt(2,n==1?18:17);
                    insert.setString(3,n==0 && variant.equals("SQL_STALE")?"PENDING":"PAID");
                    insert.setBigDecimal(4,new java.math.BigDecimal(n==0 && variant.equals("SQL_LOW_AMOUNT")?"99.99":"100.00"));
                    insert.setString(5,n==0 && variant.equals("SQL_DELETED")?"2026-12-01":null);insert.executeUpdate();
                }
            }
        }
        try(var cache=new Jedis("127.0.0.1",redisPort)) {
            cache.del("order:"+id,"orderhash:"+id,"revoked:"+id,"order:"+id+"_other");
            cache.set("order:"+id+"_other","{\"status\":\"PAID\"}");
            if(!variant.equals("REDIS_MISSING")) {
                cache.set("order:"+id,variant.equals("REDIS_STALE")?"{\"status\":\"PENDING\"}":"{\"status\":\"PAID\"}");
                if(!variant.equals("REDIS_NO_EXPIRY"))cache.expire("order:"+id,variant.equals("REDIS_LONG_TTL")?600:120);
            }
            cache.hset("orderhash:"+id,"unrelated","PAID");
            if(!variant.equals("REDIS_HASH_MISSING"))cache.hset("orderhash:"+id,"payload",variant.equals("REDIS_HASH_STALE")?"{\"status\":\"PENDING\"}":"{\"status\":\"PAID\"}");
            if(variant.equals("REDIS_REVOKED"))cache.set("revoked:"+id,"true");
        }
    }
    Map<String,Object> snapshot() throws Exception {
        var data=new LinkedHashMap<String,Object>();var rows=new ArrayList<Map<String,Object>>();
        try(var db=database("root","");var query=db.createStatement();var results=query.executeQuery("SELECT id,tenant_id,status,amount,deleted_at FROM orders")) {
            while(results.next()) {var row=new LinkedHashMap<String,Object>();for(int i=1;i<=5;i++)row.put(results.getMetaData().getColumnLabel(i),results.getObject(i));rows.add(row);}
        }
        data.put("entityId",id);data.put("tenantId",17);data.put("rows",rows);
        try(var cache=new Jedis("127.0.0.1",redisPort)) {
            data.put("value",cache.get("order:"+id));data.put("hash",cache.hget("orderhash:"+id,"payload"));
            data.put("exists",cache.exists("order:"+id));data.put("revoked",cache.exists("revoked:"+id));data.put("ttl",cache.ttl("order:"+id));
        }
        return data;
    }
    @SuppressWarnings("unchecked")
    boolean truth(Task task,Map<String,Object> state) {
        var rows=((List<Map<String,Object>>)state.get("rows")).stream().filter(r->id.equals(r.get("id")) && ((Number)r.get("tenant_id")).intValue()==17).toList();
        return switch(task.oracle()) {
            case "SQL_STATE" -> rows.size()==1 && "PAID".equals(rows.getFirst().get("status"));
            case "SQL_COUNT" -> rows.size()==1;
            case "SQL_NULL" -> rows.size()==1 && rows.getFirst().get("deleted_at")==null;
            case "SQL_ACTIVE" -> rows.stream().filter(r->r.get("deleted_at")==null).count()==1;
            case "SQL_AMOUNT" -> rows.size()==1 && new java.math.BigDecimal(rows.getFirst().get("amount").toString()).compareTo(new java.math.BigDecimal("100"))>=0;
            case "SQL_PAID_COUNT" -> rows.stream().filter(r->"PAID".equals(r.get("status"))).count()==1;
            case "REDIS_STATE" -> "{\"status\":\"PAID\"}".equals(state.get("value"));
            case "REDIS_HASH" -> "{\"status\":\"PAID\"}".equals(state.get("hash"));
            case "REDIS_PRESENT" -> Boolean.TRUE.equals(state.get("exists"));
            case "REDIS_ABSENT" -> Boolean.FALSE.equals(state.get("revoked"));
            case "REDIS_TTL" -> ((Number)state.get("ttl")).longValue()>0;
            case "REDIS_TTL_UPPER" -> ((Number)state.get("ttl")).longValue()>0 && ((Number)state.get("ttl")).longValue()<=120;
            default -> throw new IllegalArgumentException("Unknown independent oracle");
        };
    }
    void generate(Task task,int sequence) throws Exception {
        var record=new LinkedHashMap<String,Object>();record.put("taskId",task.id());record.put("modelCallSequence",sequence);record.put("attempt",1);
        var contexts=mock(ProjectContextService.class);var source=new VerificationPlan.Source("repo","module",task.kind().toLowerCase(Locale.ROOT));
        var definition=new ProjectContextService.Definition("订单支付","HTTP 成功后验证本次订单；其他订单或租户不能作为本次业务成功的证据。","",
                List.of(new ProjectContextService.Connection(source.connectionId(),"订单验证",task.kind().equals("SQL")?"mysql":"redis","not-in-model",1,"verification",task.structure())));
        when(contexts.get("repo","module","fixture")).thenReturn(new ProjectContextService.Resolved(null,definition,Map.of(),false,true));
        long start=System.nanoTime();
        try {
            var suggestion=new VerificationController(contexts,new FlowModelClient(System.getenv("OCTOPUS_LIVE_MODEL_URL"))).suggest(
                    new VerificationController.Request(source,"fixture",task.goal(),Map.of("order.id","string","tenant.id","integer","order.minimum","number"),model));
            record.put("suggestion",suggestion);record.put("status",suggestion.plan()==null?"ABSTAIN":"GENERATED");
            if(suggestion.plan()!=null){record.put("planHash",hash(suggestion.plan()));candidates.put(task.id(),suggestion);}
        } catch(RuntimeException e) {record.put("status",e instanceof FlowFailure?"MODEL_ERROR":"REJECTED");record.put("error",e.getMessage());}
        record.put("latencyMillis",(System.nanoTime()-start)/1_000_000);verify(contexts,never()).runtimeConnection(any(),any(),any());
        write(out.resolve("trials/"+task.id()+"/generation.json"),record);
        System.out.println("GENERATED "+task.id()+" "+record.get("status"));
    }
    void execute(Task task,VerificationPlan plan,String variant,TestIR ir,Compilation compilation,ExecutionProfile profile) throws Exception {
        fault=variant;apply("REFERENCE");
        Path path=out.resolve("trials/"+task.id()+"/runs/"+variant.toLowerCase(Locale.ROOT));assertFalse(Files.exists(path));
        boolean sql=plan.kind().equals("SQL"),infrastructure=variant.equals("INFRASTRUCTURE");
        var connection=sql?new VerificationRuntime.ConnectionSettings("mysql","127.0.0.1",sqlPort,"verification","plain","live_reader",infrastructure?"incorrect":PASSWORD)
                :new VerificationRuntime.ConnectionSettings("redis","127.0.0.1",infrastructure?1:redisPort,"0","plain","","");
        var result=new JmeterProcessExecutor().execute(Path.of(System.getenv("JMETER_HOME")),path,compilation,profile,60,new AtomicBoolean(),Map.of(DatastoreChecks.key(plan.connection()),connection));
        var state=snapshot();boolean expected=truth(task,state);
        boolean httpObserved=result.samples().stream().anyMatch(s->s.label().equals("step:pay") && s.responseCode().equals("200"));
        assertTrue(httpObserved,"Fixture HTTP was not executed: "+task.id()+" "+variant);
        assertEquals(variant.equals("REFERENCE") || infrastructure,expected,"Independent fixture state is wrong");
        assertEquals(1,result.samples().stream().filter(s->s.label().equals("step:pay")).count(),"Mixed run evidence");
        write(path.resolve("evidence.json"),Map.of("variant",variant,"candidateHash",hash(plan),"irHash",hash(ir),"result",result,"state",state,"oracleTruth",expected,"httpObserved",httpObserved));
        assertFalse(Files.exists(path.resolve("connections.json")));
        try(var files=Files.list(path)){for(var file:files.filter(Files::isRegularFile).toList())assertFalse(Files.readString(file).contains(PASSWORD),"Fixture credential leaked");}
        if(infrastructure)assertEquals("INCONCLUSIVE",result.verdict());
        System.out.println("EXECUTED "+task.id()+" "+variant+" "+result.verdict());
    }
    @Test void measureOneFrozenGenerationPerTaskAgainstReferenceAndFaults() throws Exception {
        var corpus=read(Files.readString(Path.of(System.getenv("OCTOPUS_LIVE_CORPUS"))),Corpus.class);
        assertEquals(1,corpus.attemptsPerTask());assertEquals(14,corpus.cases().size());
        initialize();
        try {
            var calibration=new ArrayList<Map<String,Object>>();
            for(var task:corpus.cases())if(!task.abstain()) {
                apply("REFERENCE");assertTrue(truth(task,snapshot()));
                for(String variant:task.faults()){apply(variant);var state=snapshot();assertFalse(truth(task,state));calibration.add(Map.of("taskId",task.id(),"variant",variant,"valid",true,"state",state));}
            }
            write(out.resolve("calibration.json"),calibration);assertEquals(19,calibration.size());
            int sequence=0;for(var task:corpus.cases())generate(task,++sequence);
            write(out.resolve("generation-frozen.json"),candidates.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,e->hash(e.getValue().plan()))));
            var infrastructureKinds=new HashSet<String>();
            for(var task:corpus.cases())if(!task.abstain() && candidates.containsKey(task.id())) {
                var plan=candidates.get(task.id()).plan();var directory=out.resolve("trials/"+task.id());
                try {
                    var item=DatastoreDesignTest.item(List.of(plan));
                    var context=new DatastoreDesign.Context(Map.of(plan.connection(),plan.kind()),Map.of("tenant.id",new Variable("integer",false),"order.minimum",new Variable("number",false)));
                    CaseDesign.validate(item.execution(),Set.of(DatastoreDesignTest.operation().ref()),Set.of("S1"));
                    var flow=DesignedCaseCompiler.materialize(item,Map.of(DatastoreDesignTest.operation().ref(),DatastoreDesignTest.operation()),"live-fixture",context);
                    var ir=DatastoreDesignTest.compile(flow);var registry=new CapabilityRegistry();
                    var values=new HashMap<String,Object>();flow.initialContext().forEach((key,value)->values.put(key,key.equals("tenant.id")?17:100));
                    var profile=new ExecutionProfile(Map.of("shop.orders",new Target("http://127.0.0.1:"+http.getAddress().getPort())),values,Map.of(),"fixture");
                    var compilation=new JmxCompiler(new IrValidator(registry),registry).compile(ir,profile);
                    write(directory.resolve("frozen.json"),Map.of("flow",flow,"ir",ir,"plan",plan,"planHash",hash(plan)));
                    execute(task,plan,"REFERENCE",ir,compilation,profile);
                    for(String variant:task.faults())execute(task,plan,variant,ir,compilation,profile);
                    if(infrastructureKinds.add(task.kind()))execute(task,plan,"INFRASTRUCTURE",ir,compilation,profile);
                } catch(IllegalArgumentException e){write(directory.resolve("compile-error.json"),Map.of("error",e.getMessage()));}
            }
            write(out.resolve("measurement-complete.json"),Map.of("tasks",corpus.cases().size(),"calibratedFaults",calibration.size(),"model",model,"origin","LIVE_LLM"));
        } finally {if(http!=null)http.stop(0);}
    }
}
