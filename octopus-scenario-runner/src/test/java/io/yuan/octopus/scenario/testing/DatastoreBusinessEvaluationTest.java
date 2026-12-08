package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Existing confirmed business cases, real HTTP/SQL and real model; no business writes. */
@EnabledIfEnvironmentVariable(named="OCTOPUS_BUSINESS_LIVE",matches="true")
class DatastoreBusinessEvaluationTest {
    final Path out=Path.of(System.getenv("OCTOPUS_LIVE_OUTPUT"));
    final String model=System.getenv("OCTOPUS_LIVE_MODEL");
    final VerificationPlan.Source source=new VerificationPlan.Source("octopus-self-validation-7eda852fd7","code-intelligence","business_mysql");
    static final Map<String,String> VARIABLES=Map.of("task.id","integer","expected.status","string","expected.count","integer","expected.commit","string");
    static Map<String,String> availableVariables(Task task) {
        // A 404 has no task.id output; never advertise a variable the case cannot produce.
        return task.flow().equals("missing")?Map.of("expected.count","integer"):VARIABLES;
    }
    final Map<String,Object> values=Map.of("analysisTaskId",5,"expected.status","COMPLETED","expected.count",1,"expected.commit","7eda852fd72e38fb60bf6db695158ff5100396de");
    final Map<String,Operation> operations=new LinkedHashMap<>();
    record Task(String id,String flow,String call,String goal,String table,boolean count,String field,String path,String op,String expectedKey,Object expectedValue,Object badValue) {}
    final List<Task> tasks=List.of(
        new Task("task-status","detail","c1","按本次 HTTP 输出 task.id 查询 analysis_task.status，必须等于环境 expected.status。","analysis_task",false,"status","$.rows[0].status","EQ","expected.status","COMPLETED","FAILED"),
        new Task("task-count","detail","c1","按本次 HTTP 输出 task.id 查询 analysis_task 的 COUNT，必须等于整数环境 expected.count（本用例为 1）。","analysis_task",true,null,"$.rows[0].count","EQ","expected.count",1,2),
        new Task("completed-steps","detail","c1","按本次 HTTP 输出 task.id 对 analysis_task_step.task_id 精确过滤，且 status=COMPLETED，COUNT 必须等于整数环境 expected.count（本用例为 2）。","analysis_task_step",true,null,"$.rows[0].count","EQ","expected.count",2,3),
        new Task("task-error-null","detail","c1","按本次 HTTP 输出 task.id 查询 analysis_task.error_message，要求该行存在且 error_message 为数据库 NULL；使用 IS_NULL，不能把没有行当作 NULL。","analysis_task",false,"error_message","$.rows[0].error_message","IS_NULL",null,null,null),
        new Task("task-version","detail","c1","按本次 HTTP 输出 task.id 查询 analysis_task.commit_id，必须等于环境 expected.commit。","analysis_task",false,"commit_id","$.rows[0].commit_id","EQ","expected.commit","7eda852fd72e38fb60bf6db695158ff5100396de","0000000000000000000000000000000000000000"),
        new Task("missing-task-count","missing","T02-C2","本次 HTTP 查询固定的不存在任务 -1 返回 404。对 analysis_task 按 id=-1 精确过滤，COUNT 必须等于整数环境 expected.count（本用例为 0）。","analysis_task",true,null,"$.rows[0].count","EQ","expected.count",0,1));

    void write(String path,Object value) throws Exception {Path file=out.resolve(path);Files.createDirectories(file.getParent());Files.writeString(file,canonical(value));}
    FlowRevision saved(String name) throws Exception {return read(Files.readString(out.resolve(name+"-flow.json")),FlowRevision.class);}
    TestIR compile(FlowRevision revision) {
        var store=mock(BusinessKnowledgeStore.class);operations.forEach((key,op)->when(store.operation(key)).thenReturn(op));
        var flow=revision.definition();when(store.flow(flow.flowId(),flow.revision())).thenReturn(revision);
        return new ScenarioPlanner(store,new IrValidator(new CapabilityRegistry())).generate(flow.flowId(),flow.revision(),flow.testPoints().getFirst().id(),List.of());
    }
    List<Map<String,Object>> snapshot() throws Exception {
        var rows=new ArrayList<Map<String,Object>>();
        try(var db=DriverManager.getConnection("jdbc:mysql://127.0.0.1:3306/"+System.getenv("OCTOPUS_BUSINESS_DB")+"?sslMode=DISABLED&allowPublicKeyRetrieval=true",System.getenv("OCTOPUS_BUSINESS_USER"),System.getenv("OCTOPUS_BUSINESS_PASSWORD"))) {
            db.setReadOnly(true);db.setAutoCommit(false);
            for(String sql:List.of("SELECT id,status,commit_id,branch,error_message,updated_at FROM analysis_task WHERE id IN (5,-1) ORDER BY id",
                    "SELECT id,task_id,step_name,status,error_message FROM analysis_task_step WHERE task_id=5 ORDER BY id")) {
                try(var statement=db.createStatement()){statement.setQueryTimeout(10);try(var rs=statement.executeQuery(sql)) {
                    while(rs.next()){var row=new TreeMap<String,Object>();for(int i=1;i<=rs.getMetaData().getColumnCount();i++)row.put(rs.getMetaData().getColumnLabel(i),rs.getObject(i)==null?null:rs.getObject(i).toString());rows.add(row);}
                }}
            }
            db.rollback();
        }
        return rows;
    }
    VerificationController controller() {
        var contexts=mock(ProjectContextService.class);
        var definition=new ProjectContextService.Definition("Octopus 已确认的分析任务查询用例","按本次任务 ID 关联，不允许其他任务或其他提交充当成功证据。只读查询。","",
                List.of(new ProjectContextService.Connection(source.connectionId(),"本地业务 MySQL","mysql","not-sent-to-model",3306,"not-sent-to-model",
                "来源：code-intelligence/entity/AnalysisTask.java 与 AnalysisTaskStep.java。analysis_task(id BIGINT PRIMARY KEY,status VARCHAR(20),commit_id VARCHAR(100),branch VARCHAR(200),error_message TEXT NULL); analysis_task_step(id BIGINT PRIMARY KEY,task_id BIGINT,step_name VARCHAR(50),status VARCHAR(20),error_message TEXT NULL)。task_id 关联 analysis_task.id。")));
        when(contexts.get(source.repositoryKey(),source.modulePath(),"self-validation")).thenReturn(new ProjectContextService.Resolved(null,definition,Map.of(),false,true));
        return new VerificationController(contexts,new FlowModelClient(System.getenv("OCTOPUS_LIVE_MODEL_URL")));
    }
    static List<String> semanticIssues(Task task,VerificationPlan plan) {
        var issues=new ArrayList<String>();var sql=plan.sql();
        if(sql==null || !"SQL".equals(plan.kind()))return List.of("Not SQL");
        // On the primary-key task table, COUNT(id AND property=expected)=1 is
        // equivalent to fetching that one row and comparing its property.
        boolean equivalentCount=task.field()!=null && task.expectedKey()!=null && sql.count()
                && sql.where().stream().anyMatch(f->task.field().equals(f.column()) && "EQ".equals(f.operator())
                && "context".equals(f.value().source()) && task.expectedKey().equals(f.value().value()))
                && "$.rows[0].count".equals(plan.expect().path()) && "EQ".equals(plan.expect().operator())
                && plan.expect().value()!=null && "literal".equals(plan.expect().value().source())
                && plan.expect().value().value() instanceof Number n && new java.math.BigDecimal(n.toString()).compareTo(java.math.BigDecimal.ONE)==0;
        if(!task.table().equals(sql.table()) || task.count()!=sql.count() && !equivalentCount)issues.add("Wrong table or aggregation");
        if(task.field()!=null && !sql.columns().contains(task.field()) && !equivalentCount)issues.add("Missing selected business column");
        String field=task.table().equals("analysis_task_step")?"task_id":"id";
        if(sql.where().stream().noneMatch(f->field.equals(f.column()) && "EQ".equals(f.operator()) &&
                (task.id().equals("missing-task-count")?"literal".equals(f.value().source()) && f.value().value() instanceof Number n && n.longValue()==-1:
                "context".equals(f.value().source()) && "task.id".equals(f.value().value()))))issues.add("Missing exact task correlation");
        if(task.id().equals("completed-steps") && sql.where().stream().noneMatch(f->"status".equals(f.column()) && "EQ".equals(f.operator()) && "literal".equals(f.value().source()) && "COMPLETED".equals(f.value().value())))issues.add("Missing completed-step filter");
        var e=plan.expect();if(!equivalentCount && (!task.path().equals(e.path()) || !task.op().equals(e.operator())))issues.add("Wrong expectation semantics");
        if(!equivalentCount && task.expectedKey()!=null && (e.value()==null || !"context".equals(e.value().source()) || !task.expectedKey().equals(e.value().value())))issues.add("Expected environment value not bound");
        return issues;
    }
    TestIR augment(Task task,VerificationPlan plan) throws Exception {
        var original=saved(task.flow()).definition();var trace=original.testPoints().getFirst().design();var calls=new ArrayList<CaseDesign.Call>();
        for(var call:trace.intent().calls()) {
            if(!call.id().equals(task.call())){calls.add(call);continue;}
            var outputs=new ArrayList<>(call.outputs());if(task.flow().equals("detail"))outputs.add(new Output("task.id","$.body.data.id","integer",false));
            var checks=new ArrayList<>(call.checks());checks.add(new CaseDesign.Check("business_store",DatastoreChecks.KIND,null,canonical(plan)));
            calls.add(new CaseDesign.Call(call.id(),call.operationRef(),call.inputs(),outputs,call.expectedStatus(),checks,call.evidenceIds()));
        }
        var item=new ApiTestPlanningService.Item("business_"+task.id(),original.name()+" / "+task.id(),trace.category(),trace.preconditions(),List.of(task.goal()),List.of(task.goal()),trace.evidenceIds(),"API",List.of(),new CaseDesign(calls));
        var vars=new HashMap<String,Variable>();availableVariables(task).forEach((k,t)->{if(!k.equals("task.id"))vars.put(k,new Variable(t,false));});vars.put("analysisTaskId",new Variable("integer",false));
        CaseDesign.validate(item.execution(),operations.keySet(),new HashSet<>(trace.evidenceIds()));
        var flow=DesignedCaseCompiler.materialize(item,operations,source.repositoryKey(),new DatastoreDesign.Context(Map.of(source,"SQL"),vars));
        var ir=compile(new FlowRevision(flow,hash(flow),"CONFIRMED","local-evaluation","2026-12-07"));
        write("trials/"+task.id()+"/frozen.json",Map.of("sourceFlowId",original.flowId(),"sourceFlowHash",saved(task.flow()).hash(),"plan",plan,"planHash",hash(plan),"flow",flow,"ir",ir));
        return ir;
    }
    JmeterProcessExecutor.Result execute(String name,TestIR ir,Map<String,Object> inputs,VerificationPlan plan,boolean infrastructure) throws Exception {
        var services=new HashMap<String,Target>();for(var step:ir.steps()){var op=operations.get(step.operationRef());assertEquals("GET",op.method(),"Only existing read-only HTTP cases allowed");services.put("call:"+step.id(),new Target("http://127.0.0.1:8080"));services.put(op.system()+"."+op.service(),new Target("http://127.0.0.1:8080"));}
        var initial=new TreeMap<String,Object>();ir.initialContext().keySet().forEach(k->initial.put(k,inputs.get(k)));
        var profile=new ExecutionProfile(services,initial,Map.of(),"self-validation");var registry=new CapabilityRegistry();
        var compilation=new JmxCompiler(new IrValidator(registry),registry).compile(ir,profile);
        Map<String,VerificationRuntime.ConnectionSettings> connections=plan==null?Map.of():Map.of(DatastoreChecks.key(source),new VerificationRuntime.ConnectionSettings("mysql","127.0.0.1",infrastructure?1:3306,System.getenv("OCTOPUS_BUSINESS_DB"),"plain",System.getenv("OCTOPUS_BUSINESS_USER"),System.getenv("OCTOPUS_BUSINESS_PASSWORD")));
        var directory=out.resolve("runs/"+name);var result=new JmeterProcessExecutor().execute(Path.of(System.getenv("JMETER_HOME")),directory,compilation,profile,90,new AtomicBoolean(),connections);
        write("runs/"+name+"/evidence.json",Map.of("irHash",hash(ir),"planHash",plan==null?"none":hash(plan),"result",result,"profile",profile));
        assertFalse(Files.exists(directory.resolve("connections.json")));System.out.println("BUSINESS "+name+" "+result.verdict());return result;
    }
    @Test void runSavedCasesAndFrozenRealModelSqlAgainstActualBusinessState() throws Exception {
        for(var op:read(Files.readString(out.resolve("operations.json")),Operation[].class))operations.put(op.ref(),op);
        var before=snapshot();write("sql-before.json",before);
        assertEquals(3,before.size());assertEquals("5",before.getFirst().get("id"));assertEquals("COMPLETED",before.getFirst().get("status"));
        var baselines=new LinkedHashMap<String,String>();
        for(String name:List.of("detail","missing","chain"))baselines.put(name,execute("saved-"+name,compile(saved(name)),values,null,false).verdict());
        var controller=controller();var candidates=new LinkedHashMap<String,VerificationPlan>();var semantics=new LinkedHashMap<String,List<String>>();
        for(var task:tasks) {
            var record=new LinkedHashMap<String,Object>();record.put("task",task);record.put("attempt",1);
            try {
                var suggestion=controller.suggest(new VerificationController.Request(source,"self-validation",task.goal(),availableVariables(task),model));record.put("suggestion",suggestion);
                if(suggestion.plan()!=null){candidates.put(task.id(),suggestion.plan());semantics.put(task.id(),semanticIssues(task,suggestion.plan()));record.put("semanticIssues",semantics.get(task.id()));}
            }catch(RuntimeException e){record.put("error",e.getMessage());}
            write("trials/"+task.id()+"/generation.json",record);
        }
        write("generation-frozen.json",candidates.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,e->hash(e.getValue()))));
        int correct=0,controls=0;boolean infrastructureDone=false;var results=new ArrayList<Map<String,Object>>();
        for(var task:tasks)if(candidates.containsKey(task.id())) {
            var record=new LinkedHashMap<String,Object>();record.put("id",task.id());var plan=candidates.get(task.id());
            try {
                var ir=augment(task,plan);var initial=new HashMap<String,Object>(values);if(task.expectedKey()!=null)initial.put(task.expectedKey(),task.expectedValue());
                var reference=execute(task.id()+"-reference",ir,initial,plan,false);record.put("reference",reference.verdict());
                boolean valid="PASS".equals(reference.verdict()) && semantics.get(task.id()).isEmpty();if(valid)correct++;
                if(task.badValue()!=null){initial.put(task.expectedKey(),task.badValue());var control=execute(task.id()+"-wrong-expectation",ir,initial,plan,false);record.put("negativeControl",control.verdict());
                    if(valid && "FAIL".equals(control.verdict()) && control.samples().stream().anyMatch(s->s.label().startsWith("verify:") && "VERIFY_MISMATCH".equals(s.responseCode())))controls++;
                    initial.put(task.expectedKey(),task.expectedValue());}
                if(!infrastructureDone){var result=execute(task.id()+"-unreachable",ir,initial,plan,true);record.put("infrastructure",result.verdict());assertEquals("INCONCLUSIVE",result.verdict());infrastructureDone=true;}
            }catch(IllegalArgumentException e){record.put("error",e.getMessage());}
            results.add(record);
        }
        var after=snapshot();write("sql-after.json",after);assertEquals(canonical(before),canonical(after),"Business rows changed during read-only evaluation");
        write("measurement-complete.json",Map.of("savedCases",baselines,"generationTasks",tasks.size(),"generationCorrect",correct,"negativeControls",5,"negativeControlsDetected",controls,
                "infrastructureChecked",infrastructureDone,"businessRowsUnchanged",true,"trials",results,"defectRecall","NOT_MEASURED_NO_BUSINESS_FAULT_INJECTION"));
    }
}
