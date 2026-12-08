package io.yuan.octopus.scenario.testing;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import redis.clients.jedis.Jedis;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Octopus API + isolated cache-aside adapter. Not a deployed Octopus Redis feature. */
@EnabledIfEnvironmentVariable(named="OCTOPUS_REDIS_BUSINESS",matches="true")
class RedisBusinessEvaluationTest {
    static final String PREFIX="octopus:analysis-task:self-validation:", KEY=PREFIX+"5";
    final int port=Integer.parseInt(System.getenv("OCTOPUS_DATASTORE_REDIS_PORT"));
    final Path out=Path.of(System.getenv("OCTOPUS_LIVE_OUTPUT"));
    final String model=System.getenv("OCTOPUS_LIVE_MODEL");
    final HttpClient http=HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
    final AtomicInteger backendRequests=new AtomicInteger(),cacheHits=new AtomicInteger();
    final VerificationPlan.Source source=new VerificationPlan.Source("octopus-self-validation-7eda852fd7","code-intelligence","task_cache");
    final DatastoreBusinessEvaluationTest harness=new DatastoreBusinessEvaluationTest();
    final Operation invalidate=new Operation("eval.task-cache.invalidate","v1","octopus-cache-evaluation","adapter","DELETE","/api/analysis/tasks/{taskId}/cache",
        Map.of("path.taskId",new Port("path","taskId","integer",true,null)),Map.of(),Map.of("200",Map.of("type","object","properties",Map.of("success",Map.of("type","boolean")))),
        List.of(),new Source("MANUAL","RedisBusinessEvaluationTest","isolated-cache-adapter"),List.of("http","json"),null);
    volatile String fault="REFERENCE";
    volatile boolean hashMode=false;
    HttpServer adapter;
    record Task(String id,String command,String goal,String oracle,List<String> faults) {}
    final List<Task> tasks=List.of(
        new Task("cache-status","GET","GET 缓存完整 API 响应 JSON，要求 $.value.data.status 等于字符串 COMPLETED。key 用本次 HTTP 输出 task.id。","STATUS",List.of("STALE_STATUS","WRONG_ENTITY")),
        new Task("cache-version","GET","GET 缓存完整 API 响应 JSON，要求 $.value.data.commitId 等于环境 expected.commit。key 用本次 HTTP 输出 task.id。","VERSION",List.of("STALE_COMMIT","MISSING")),
        new Task("cache-hash","HGET","本任务采用 Hash 缓存，HGET 字段 payload 内为完整 API 响应 JSON，要求 $.value.data.status 等于字符串 COMPLETED。key 用本次 HTTP 输出 task.id。","HASH",List.of("STALE_STATUS","MISSING_FIELD")),
        new Task("cache-present","EXISTS","首次查询任务成功后，使用 EXISTS 验证本次 HTTP 输出 task.id 的缓存 key 存在，预期布尔 true。","PRESENT",List.of("MISSING")),
        new Task("cache-ttl-positive","TTL","首次查询后缓存必须配置有效过期：TTL 必须大于数值 0，不能接受 -1 永久或 -2 不存在。key 用本次 HTTP 输出 task.id。","TTL_POSITIVE",List.of("NO_TTL","MISSING")),
        new Task("cache-ttl-upper","TTL","TTL 必须小于等于数值 120 秒。key 用本次 HTTP 输出 task.id。此项只验证上界，存在性和正数下界由其他独立用例验证。","TTL_UPPER",List.of("LONG_TTL")),
        new Task("cache-invalidated","EXISTS","先 GET 真实任务并缓存，再调用测试缓存适配层 DELETE /api/analysis/tasks/{taskId}/cache；使用 EXISTS 验证上游 HTTP 输出 task.id 的缓存不存在，预期布尔 false。","ABSENT",List.of("SKIP_INVALIDATION")));

    Jedis cache(){assertNotEquals(6379,port,"Only isolated Redis allowed");return new Jedis("127.0.0.1",port);}
    void write(String path,Object data) throws Exception {harness.write(path,data);}
    String backend() throws Exception {
        var response=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/api/analysis/tasks/5")).timeout(java.time.Duration.ofSeconds(15)).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());var data=JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("data");
        assertEquals(5,data.get("id").getAsInt());assertEquals("COMPLETED",data.get("status").getAsString());return response.body();
    }
    void start() throws Exception {
        adapter=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        adapter.createContext("/api/analysis/tasks/",exchange->{
            try(var redis=cache()) {
                String body;
                if(exchange.getRequestMethod().equals("DELETE") && exchange.getRequestURI().getPath().equals("/api/analysis/tasks/5/cache")) {
                    if(!fault.equals("SKIP_INVALIDATION"))redis.del(KEY);
                    body="{\"success\":true}";
                } else if(exchange.getRequestMethod().equals("GET") && exchange.getRequestURI().getPath().equals("/api/analysis/tasks/5")) {
                    body=hashMode?redis.hget(KEY,"payload"):redis.get(KEY);
                    if(body!=null)cacheHits.incrementAndGet();
                    else {
                        body=backend();backendRequests.incrementAndGet();
                        var stored=JsonParser.parseString(body).getAsJsonObject();
                        if(fault.equals("STALE_STATUS"))stored.getAsJsonObject("data").addProperty("status","PENDING");
                        if(fault.equals("STALE_COMMIT"))stored.getAsJsonObject("data").addProperty("commitId","0".repeat(40));
                        if(!fault.equals("MISSING")) {
                            String key=fault.equals("WRONG_ENTITY")?PREFIX+"6":KEY;
                            if(hashMode)redis.hset(key,fault.equals("MISSING_FIELD")?"unrelated":"payload",stored.toString());else redis.set(key,stored.toString());
                            if(!fault.equals("NO_TTL"))redis.expire(key,fault.equals("LONG_TTL")?600:120);
                        }
                    }
                } else {exchange.sendResponseHeaders(404,-1);return;}
                byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
            }catch(Exception e){exchange.sendResponseHeaders(500,-1);}finally{exchange.close();}
        });adapter.start();
    }
    String url(String path){return "http://127.0.0.1:"+adapter.getAddress().getPort()+path;}
    void request(String method,String path) throws Exception {
        var response=http.send(HttpRequest.newBuilder(URI.create(url(path))).timeout(java.time.Duration.ofSeconds(20)).method(method,HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());assertEquals(200,response.statusCode());
    }
    void reset(String variant,boolean hash) {
        fault=variant;hashMode=hash;try(var redis=cache()){redis.del(KEY,PREFIX+"6");}
    }
    Map<String,Object> snapshot() {
        try(var redis=cache()) {
            var result=new LinkedHashMap<String,Object>();result.put("key",KEY);result.put("exists",redis.exists(KEY));result.put("ttl",redis.ttl(KEY));
            String payload=hashMode?redis.hget(KEY,"payload"):redis.get(KEY);result.put("payload",payload==null?null:JsonParser.parseString(payload));
            result.put("decoyExists",redis.exists(PREFIX+"6"));return result;
        }
    }
    boolean truth(Task task,Map<String,Object> state) {
        var payload=state.get("payload")==null?null:JsonParser.parseString(state.get("payload").toString()).getAsJsonObject().getAsJsonObject("data");
        return switch(task.oracle()) {
            case "STATUS","HASH" -> payload!=null && payload.get("id").getAsInt()==5 && payload.get("status").getAsString().equals("COMPLETED");
            case "VERSION" -> payload!=null && payload.get("commitId").getAsString().equals(harness.values.get("expected.commit"));
            case "PRESENT" -> Boolean.TRUE.equals(state.get("exists"));
            case "ABSENT" -> Boolean.FALSE.equals(state.get("exists"));
            case "TTL_POSITIVE" -> ((Number)state.get("ttl")).longValue()>0;
            case "TTL_UPPER" -> ((Number)state.get("ttl")).longValue()<=120;
            default -> throw new IllegalArgumentException();
        };
    }
    List<String> semantics(Task task,VerificationPlan plan) {
        var errors=new ArrayList<String>();if(!"REDIS".equals(plan.kind()) || plan.redis()==null)return List.of("Not Redis");var r=plan.redis();var e=plan.expect();
        if(!task.command().equals(r.command()) || !PREFIX.equals(r.keyPrefix()) || !"context".equals(r.key().source()) || !"task.id".equals(r.key().value()))errors.add("Wrong command or task key");
        if(task.command().equals("HGET") && !"payload".equals(r.field()))errors.add("Wrong Hash field");
        Object v=e.value()==null?null:e.value().value();boolean literal=e.value()!=null && "literal".equals(e.value().source());
        boolean valid=switch(task.oracle()) {
            case "STATUS","HASH" -> "$.value.data.status".equals(e.path()) && "EQ".equals(e.operator()) && literal && "COMPLETED".equals(v);
            case "VERSION" -> "$.value.data.commitId".equals(e.path()) && "EQ".equals(e.operator()) && e.value()!=null && "context".equals(e.value().source()) && "expected.commit".equals(v);
            case "PRESENT","ABSENT" -> "$.value".equals(e.path()) && "EQ".equals(e.operator()) && literal && Boolean.valueOf(task.oracle().equals("PRESENT")).equals(v);
            case "TTL_POSITIVE" -> "$.value".equals(e.path()) && literal && v instanceof Number n && ("GT".equals(e.operator()) && n.doubleValue()==0 || "GE".equals(e.operator()) && n.doubleValue()==1);
            case "TTL_UPPER" -> "$.value".equals(e.path()) && literal && v instanceof Number n && ("LE".equals(e.operator()) && n.doubleValue()==120 || "LT".equals(e.operator()) && n.doubleValue()==121);
            default -> false;
        };if(!valid)errors.add("Wrong business expectation");return errors;
    }
    VerificationController controller() {
        var contexts=mock(ProjectContextService.class);
        var definition=new ProjectContextService.Definition("Octopus 分析任务详情的测试缓存适配层","上游是真实 GET /api/analysis/tasks/{taskId}，缓存完整响应；默认过期 120 秒。失效接口只操作隔离缓存。","",
            List.of(new ProjectContextService.Connection(source.connectionId(),"任务详情缓存","redis","not-sent-to-model",1,"0",
            "key 格式："+PREFIX+"{task.id}，task.id 为 HTTP 响应 $.body.data.id 的整数。字符串模式 GET 返回完整 JSON：{code:200,success:true,data:{id:integer,status:string,commitId:string,steps:array}}。Hash 模式同名 key 的 payload 字段存储相同 JSON，GET 与 HGET 为独立配置场景。EXISTS 返回 boolean；TTL 返回整数秒，-1 永久，-2 缺失。")));
        when(contexts.get(source.repositoryKey(),source.modulePath(),"self-validation")).thenReturn(new ProjectContextService.Resolved(null,definition,Map.of(),false,true));
        return new VerificationController(contexts,new FlowModelClient(System.getenv("OCTOPUS_LIVE_MODEL_URL")));
    }
    TestIR compile(Task task,VerificationPlan plan) throws Exception {
        var original=harness.saved("detail").definition();var trace=original.testPoints().getFirst().design();var call=trace.intent().calls().getFirst();
        var outputs=new ArrayList<>(call.outputs());outputs.add(new Output("task.id","$.body.data.id","integer",false));var checks=new ArrayList<>(call.checks());
        var dataCheck=new CaseDesign.Check("cache",DatastoreChecks.KIND,null,canonical(plan));var calls=new ArrayList<CaseDesign.Call>();
        boolean deleting=task.oracle().equals("ABSENT");if(!deleting)checks.add(dataCheck);
        calls.add(new CaseDesign.Call(call.id(),call.operationRef(),call.inputs(),outputs,200,checks,call.evidenceIds()));
        var evidence=new ArrayList<>(trace.evidenceIds());if(deleting){evidence.add("cache-adapter");calls.add(new CaseDesign.Call("invalidate",invalidate.ref(),List.of(new CaseDesign.Input("path.taskId","context","\"task.id\"")),List.of(),200,List.of(new CaseDesign.Check("ok","JSON_EQUALS","$.success","true"),dataCheck),List.of("cache-adapter")));}
        var item=new ApiTestPlanningService.Item("redis_"+task.id(),task.goal(),"NORMAL",trace.preconditions(),List.of(task.goal()),List.of(task.goal()),evidence,"INTEGRATION",List.of(),new CaseDesign(calls));
        CaseDesign.validate(item.execution(),harness.operations.keySet(),new HashSet<>(evidence));
        var flow=DesignedCaseCompiler.materialize(item,harness.operations,"real-api-test-cache",new DatastoreDesign.Context(Map.of(source,"REDIS"),Map.of("analysisTaskId",new Variable("integer",false),"expected.commit",new Variable("string",false))));
        var ir=harness.compile(new FlowRevision(flow,hash(flow),"CONFIRMED","isolated-evaluation","2026-12-07"));
        write("trials/"+task.id()+"/frozen.json",Map.of("sourceFlow",original.flowId(),"sourceHash",harness.saved("detail").hash(),"cacheAdapterIsTestOnly",true,"plan",plan,"planHash",hash(plan),"flow",flow,"ir",ir));return ir;
    }
    JmeterProcessExecutor.Result execute(Task task,VerificationPlan plan,TestIR ir,String variant) throws Exception {
        reset(variant,task.command().equals("HGET"));var services=new HashMap<String,Target>();ir.steps().forEach(s->services.put("call:"+s.id(),new Target(url(""))));
        var initial=new TreeMap<String,Object>();ir.initialContext().keySet().forEach(k->initial.put(k,harness.values.get(k)));var profile=new ExecutionProfile(services,initial,Map.of(),"self-validation");
        var registry=new CapabilityRegistry();var compiled=new JmxCompiler(new IrValidator(registry),registry).compile(ir,profile);
        String path="trials/"+task.id()+"/runs/"+variant.toLowerCase(Locale.ROOT);boolean infrastructure=variant.equals("INFRASTRUCTURE");int before=backendRequests.get();
        var result=new JmeterProcessExecutor().execute(Path.of(System.getenv("JMETER_HOME")),out.resolve(path),compiled,profile,90,new AtomicBoolean(),Map.of(DatastoreChecks.key(source),new VerificationRuntime.ConnectionSettings("redis","127.0.0.1",infrastructure?1:port,"0","plain","","")));
        var state=snapshot();assertEquals(1,backendRequests.get()-before,"Each cold-cache run must reach the real API once");boolean expected=truth(task,state);
        assertEquals(variant.equals("REFERENCE") || infrastructure,expected,"Independent cache oracle did not observe the intended fault");
        assertTrue(result.samples().stream().anyMatch(s->s.label().equals("step:c1") && s.responseCode().equals("200")));
        write(path+"/evidence.json",Map.of("variant",variant,"planHash",hash(plan),"irHash",hash(ir),"result",result,"state",state,"oracleTruth",expected,"realBackendRequests",backendRequests.get()-before));
        System.out.println("REDIS BUSINESS "+task.id()+" "+variant+" "+result.verdict());return result;
    }
    @Test void evaluateActualApiCacheWithFrozenRealModelCandidatesAndIsolatedFaults() throws Exception {
        for(var op:read(Files.readString(out.resolve("operations.json")),Operation[].class))harness.operations.put(op.ref(),op);harness.operations.put(invalidate.ref(),invalidate);
        String original=backend();start();
        try {
            var functional=new ArrayList<Map<String,Object>>();
            for(boolean hash:List.of(false,true)) {
                reset("REFERENCE",hash);int before=backendRequests.get(),hits=cacheHits.get();request("GET","/api/analysis/tasks/5");request("GET","/api/analysis/tasks/5");
                assertEquals(1,backendRequests.get()-before);assertEquals(1,cacheHits.get()-hits);request("DELETE","/api/analysis/tasks/5/cache");try(var redis=cache()){assertFalse(redis.exists(KEY));}
                request("GET","/api/analysis/tasks/5");assertEquals(2,backendRequests.get()-before);try(var redis=cache()){redis.expire(KEY,1);}
                long deadline=System.nanoTime()+java.time.Duration.ofSeconds(3).toNanos();try(var redis=cache()){while(redis.exists(KEY) && System.nanoTime()<deadline)Thread.sleep(50);assertFalse(redis.exists(KEY));}
                functional.add(Map.of("mode",hash?"HASH":"STRING","coldMiss",true,"cacheHit",true,"invalidationReload",true,"actualExpiry",true));
            }write("cache-functional.json",functional);
            // Calibrate all target faults independently before any model output exists.
            var calibration=new ArrayList<Map<String,Object>>();for(var task:tasks)for(String variant:task.faults()) {
                reset(variant,task.command().equals("HGET"));request("GET","/api/analysis/tasks/5");if(task.oracle().equals("ABSENT"))request("DELETE","/api/analysis/tasks/5/cache");
                var state=snapshot();assertFalse(truth(task,state));calibration.add(Map.of("task",task.id(),"variant",variant,"state",state,"valid",true));
            }assertEquals(11,calibration.size());write("calibration.json",calibration);
            var candidates=new LinkedHashMap<String,VerificationPlan>();var semantic=new HashMap<String,List<String>>();var controller=controller();
            for(var task:tasks) {
                var record=new LinkedHashMap<String,Object>();record.put("task",task);record.put("attempt",1);
                try{var suggestion=controller.suggest(new VerificationController.Request(source,"self-validation",task.goal(),Map.of("task.id","integer","expected.commit","string"),model));record.put("suggestion",suggestion);
                    if(suggestion.plan()!=null){candidates.put(task.id(),suggestion.plan());semantic.put(task.id(),semantics(task,suggestion.plan()));record.put("semanticIssues",semantic.get(task.id()));}}
                catch(RuntimeException e){record.put("error",e.getMessage());}write("trials/"+task.id()+"/generation.json",record);
            }
            write("generation-frozen.json",candidates.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,e->hash(e.getValue()))));
            int correct=0,detected=0;boolean infrastructureDone=false;var results=new ArrayList<Map<String,Object>>();
            for(var task:tasks)if(candidates.containsKey(task.id())) {
                var plan=candidates.get(task.id());var record=new LinkedHashMap<String,Object>();record.put("id",task.id());
                try{var ir=compile(task,plan);var reference=execute(task,plan,ir,"REFERENCE");record.put("reference",reference.verdict());boolean valid="PASS".equals(reference.verdict()) && semantic.get(task.id()).isEmpty();if(valid)correct++;
                    var faults=new LinkedHashMap<String,String>();for(String variant:task.faults()){var result=execute(task,plan,ir,variant);faults.put(variant,result.verdict());if(valid && "FAIL".equals(result.verdict()) && result.samples().stream().anyMatch(s->s.label().startsWith("verify:") && "VERIFY_MISMATCH".equals(s.responseCode())))detected++;}record.put("faults",faults);
                    if(!infrastructureDone){assertEquals("INCONCLUSIVE",execute(task,plan,ir,"INFRASTRUCTURE").verdict());infrastructureDone=true;}}
                catch(IllegalArgumentException e){record.put("error",e.getMessage());}results.add(record);
            }
            assertEquals(JsonParser.parseString(original),JsonParser.parseString(backend()),"Underlying task changed during cache evaluation");
            write("measurement-complete.json",Map.of("generationTasks",tasks.size(),"generationCorrect",correct,"validFaults",11,"detectedFaults",detected,"infrastructureChecked",infrastructureDone,
                "cacheAdapterIsTestOnly",true,"businessTaskUnchanged",true,"trials",results,"functional",functional,"realBackendRequests",backendRequests.get()));
        }finally{adapter.stop(0);}
    }
}
