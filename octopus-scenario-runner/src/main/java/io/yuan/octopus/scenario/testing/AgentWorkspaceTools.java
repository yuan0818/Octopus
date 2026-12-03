package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import io.yuan.octopus.scenario.generation.CaseGenerationService;
import static io.yuan.octopus.scenario.generation.GenerationModel.*;

/** Typed adapters reuse the owning service's validation, immutable versions and idempotent execution. */
@Service
public class AgentWorkspaceTools {
    public record Result(boolean done,boolean needsInput,String childId,String summary,Artifact artifact,OrderedFlowPlanningService.Candidate draft) {}
    private final BusinessKnowledgeStore knowledge;
    private final OrderedFlowPlanningService planning;
    private final FlowChainService chains;
    private final ScenarioPlanner validator;
    private final BusinessTestExecutionService execution;
    private final ExecutionDefaultsService defaults;
    private final BusinessTestRunRepository runs;
    private final RunTriageService triage;
    private final RepositoryAnalysisService analysis;
    private final RepositoryKnowledgeChat chat;
    private final RepositoryCatalogClient catalog;
    private final CaseGenerationService cases;
    private final AgentRegressionWorkflow regression;
    @org.springframework.beans.factory.annotation.Autowired
    ApiTestPlanningService apiTestPlanning;
    @org.springframework.beans.factory.annotation.Autowired
    AgentCodeReview codeReview;
    public AgentWorkspaceTools(BusinessKnowledgeStore knowledge,OrderedFlowPlanningService planning,FlowChainService chains,
            ScenarioPlanner validator,BusinessTestExecutionService execution,ExecutionDefaultsService defaults,BusinessTestRunRepository runs,
            RunTriageService triage,RepositoryAnalysisService analysis,RepositoryKnowledgeChat chat,RepositoryCatalogClient catalog,CaseGenerationService cases,AgentRegressionWorkflow regression) {
        this.knowledge=knowledge;this.planning=planning;this.chains=chains;this.validator=validator;this.execution=execution;this.defaults=defaults;
        this.runs=runs;this.triage=triage;this.analysis=analysis;this.chat=chat;this.catalog=catalog;this.cases=cases;this.regression=regression;
    }
    public Flow baseline(Context context) {
        if(context==null || context.flowId()==null || context.flowId().isBlank()) return null;
        require(context.flowRevision()!=null && context.flowRevision()>=0,"请选择已有链路的固定版本");
        return knowledge.flow(context.flowId(),context.flowRevision()).definition();
    }
    public Flow flow(Session s) {
        var f=s.draft==null?s.baseline:s.draft.flow();require(f!=null && !f.nodes().isEmpty(),"请先选择已有链路或规划新的链路");return f;
    }
    public record RecoveredChain(String turnId,String taskId,FlowChainService.View child,String draftHash) {}
    /** A child may finish after it was resumed from the professional task page. */
    public RecoveredChain recoveredChain(Session s) {
        if(s.draft==null || s.archived || AgentWorkspaceService.working(s.current()))return null;
        for(var turn:s.turns.reversed())for(var task:turn.tasks.reversed()) {
            if(task.plan.action()!=Action.FILL_FLOW || task.childId==null || "COMPLETED".equals(task.state)
                    || !canonical(turn.context.repository()).equals(canonical(s.context.repository()))
                    || !Objects.equals(turn.context.environment(),s.context.environment()))continue;
            var child=chains.get(task.childId);
            if(!Set.of(FlowChainService.State.READY,FlowChainService.State.ACCEPTED).contains(child.state()))continue;
            if(canonical(atRevision(child.original(),s.draft.flow().revision())).equals(canonical(s.draft.flow())))
                return new RecoveredChain(turn.id,task.id,child,hash(s.draft));
        }
        return null;
    }
    static Flow atRevision(Flow f,int revision) {
        return new Flow(f.flowId(),revision,f.name(),f.initialContext(),f.nodes(),f.dependencies(),f.stateModels(),f.testPoints(),f.steps(),f.cleanup());
    }
    static OrderedFlowPlanningService.Candidate chainCandidate(Session s,FlowChainService.View child) {
        var prior=s.draft;
        var flow=atRevision(child.candidate(),prior==null?child.original().revision():prior.flow().revision());
        var questions=child.nodes().stream().flatMap(n->n.questions().stream()).distinct().toList();
        var assumptions=child.nodes().stream().flatMap(n->n.assumptions().stream()).distinct().toList();
        var plan=new OrderedFlowPlanningService.Plan(flow.name(),prior==null?List.of():prior.plan().steps(),assumptions,questions,"已根据源码补全契约、参数传递和预期；剩余问题来自本次补全");
        return new OrderedFlowPlanningService.Candidate(flow,plan,child.model(),child.operations().stream().map(Operation::ref).toList(),hash(child.operations()),child.operations(),prior==null?null:prior.repository());
    }
    static Artifact chainArtifact(Task task,FlowChainService.View child) {
        return artifact(task,"CHAIN","源码取证与链路补全",Map.of("taskId",child.id(),"state",child.state(),"changes",AgentFlowEvolution.changes(child.original(),child.candidate()),
                "evidence",child.nodes().stream().map(n->Map.of("nodeId",n.nodeId(),"label",n.label(),"sources",n.context()==null?List.of():n.context().sources(),"questions",n.questions())).toList()));
    }
    public FlowRevision apply(Session s) {
        require(s.draft!=null,"尚无可应用草稿");validator.validateDraft(s.draft.flow());
        // Retry after a lost response returns the exact already-saved revision instead of creating another one.
        var next=s.draft.flow();
        var savedRevision=knowledge.findFlow(next.flowId(),next.revision()+1);
        if(savedRevision.isPresent()) {
            var existing=savedRevision.get();
            var expected=new Flow(next.flowId(),next.revision()+1,next.name(),next.initialContext(),next.nodes(),next.dependencies(),next.stateModels(),next.testPoints(),next.steps(),next.cleanup());
            require(canonical(existing.definition()).equals(canonical(expected)),"该流程已有其他新版本，请重新选择基线后应用");confirmChainMemory(s,next);return existing;
        }
        var saved=knowledge.saveDraft(next);confirmChainMemory(s,next);return saved;
    }
    private void confirmChainMemory(Session s,Flow draft) {
        for(var turn:s.turns)for(var task:turn.tasks)if(task.plan.action()==Action.FILL_FLOW && task.childId!=null && "COMPLETED".equals(task.state)) {
            var child=chains.get(task.childId);
            if(child.state()==FlowChainService.State.READY && canonical(atRevision(child.candidate(),draft.revision())).equals(canonical(draft)))
                chains.confirm(child.id(),new FlowChainService.Confirm(hash(child.original()),hash(child.candidate())));
        }
    }
    public ExecutionProfile executionProfile(Session s,Turn turn) {
        var c=turn.context;require(c.scenarioId()!=null && !c.scenarioId().isBlank(),"请先选择已确认的测试场景");
        require(c.environment()!=null && !c.environment().isBlank(),"请选择执行环境");
        var ir=execution.load(c.scenarioId());
        if(c.flowId()!=null)require(c.flowId().equals(ir.flowId()) && Objects.equals(c.flowRevision(),ir.flowRevision()),"测试场景与选定的链路版本不同");
        if(s.draft!=null) require(canonical(s.draft.flow()).equals(canonical(knowledge.flow(ir.flowId(),ir.flowRevision()).definition())),"当前链路草稿与场景不同，请先审阅草稿并生成对应测试场景");
        if(c.repository()!=null && c.repository().repositoryKey()!=null && !c.repository().repositoryKey().isBlank()) {
            var repo=catalog.scope(c.repository().repositoryKey());var ids=repo.modules().stream().map(RepositoryCatalogClient.Module::projectId).toList();
            for(var op:ir.operations())for(var impl:op.implementations())if(ids.contains(impl.projectId()))
                require(Objects.equals(c.repository().branch(),impl.branch()) && Objects.equals(c.repository().commitId(),impl.commitId()),"测试场景代码版本与工作台目标版本不同，请先更新链路并重新生成场景");
        }
        var config=defaults.resolve(new ExecutionDefaultsService.DefaultsRequest(c.scenarioId(),c.environment()));
        require(config.warnings().isEmpty(),"执行配置待补充："+String.join("；",config.warnings()));
        return new ExecutionProfile(config.services(),config.initialContext(),Map.of(),c.environment());
    }
    public RegressionBatchService.StartRequest prepareRegression(Session s,Turn turn,Task task) {return regression.prepare(s,turn,task);}
    public Result execute(Session s,Turn turn,Task task) {
        return execute(s,turn,task,a->{});
    }
    public Result execute(Session s,Turn turn,Task task,java.util.function.Consumer<Artifact> progress) {
        var c=turn.context;var goal=executionGoal(turn,task);
        return switch(task.plan.action()) {
            case ANALYZE_IMPACT -> {
                var request=task.regressionRequest!=null?task.regressionRequest:regression.prepare(s,turn,task);var result=regression.analyze(request);
                yield done(task,"IMPACT","变更影响",result,"找到 "+result.testPoints().size()+" 个关联测试，另有 "+result.unmappedEndpoints().size()+" 个入口缺少覆盖；静态分析不代表运行已通过");
            }
            case RUN_REGRESSION -> {
                var batch=regression.run(task);
                yield new Result(!"OPEN".equals(batch.status()),false,batch.id(),"回归批次："+batch.verdict(),artifact(task,"REGRESSION","回归批次",Map.of("batchId",batch.id(),"summary",batch)),null);
            }
            case OBSERVE_REGRESSION -> {
                var batch=regression.observe(turn);
                yield new Result(true,false,batch.id(),"回归结论："+batch.verdict()+"；通过 "+batch.counts().pass()+"，失败 "+batch.counts().fail()+"，无法判定 "+batch.counts().inconclusive()+"，跳过/错误 "+(batch.counts().skipped()+batch.counts().error()),artifact(task,"REGRESSION","回归结果",Map.of("batchId",batch.id(),"summary",batch)),null);
            }
            case REVIEW_CODE -> codeReview.execute(turn,task);
            case PLAN_FLOW -> {
                Flow base=s.draft==null?s.baseline:s.draft.flow();if(base!=null && base.nodes().isEmpty())base=null;
                var history=s.messages.stream().filter(m->!Objects.equals(m.turnId(),turn.id)).skip(Math.max(0,s.messages.size()-13))
                        .map(m->new OrderedFlowPlanningService.Message(m.role(),m.content().substring(0,Math.min(3500,m.content().length())))).toList();
                var refs=c.repository()==null && base!=null?base.nodes().stream().map(FlowNode::operationRef).distinct().toList():List.<String>of();
                var request=new OrderedFlowPlanningService.Request(goal,refs,c.model(),history,turn.documents,s.draft==null?null:s.draft.plan(),c.repository());
                var candidate=planning.generate(request,base,turn.recalledMemories);
                yield new Result(true,candidate.flow().nodes().isEmpty(),null,Objects.toString(candidate.plan().reply(),"已生成链路草稿，请审阅变更"),
                        artifact(task,"FLOW","链路规划",Map.of("changes",AgentFlowEvolution.changes(base,candidate.flow()),"questions",candidate.plan().questions())),candidate.flow().nodes().isEmpty()?null:candidate);
            }
            case FILL_FLOW -> {
                require(c.environment()!=null && !c.environment().isBlank(),"补全链路前请选择环境");
                if(task.childId==null) {
                    var child=chains.create(new FlowChainService.Request(task.id.replace("-",""),flow(s),c.environment(),goal,c.model(),Map.of(),AgentEvidenceService.latest(s,c.repository())));
                    yield waiting(child.id(),"链路补全任务已委派");
                }
                var child=chains.get(task.childId);
                if("PENDING".equals(task.state) && Set.of(FlowChainService.State.FAILED,FlowChainService.State.PAUSED).contains(child.state())) {
                    child=chains.resume(child.id());yield waiting(child.id(),"已从链路补全检查点继续");
                }
                if(Set.of(FlowChainService.State.FAILED,FlowChainService.State.CANCELLED,FlowChainService.State.PAUSED).contains(child.state()))
                    yield new Result(true,true,child.id(),Objects.toString(child.error(),"补全任务已暂停或取消，可在任务详情中继续"),artifact(task,"CHAIN","链路补全",Map.of("taskId",child.id(),"state",child.state())),null);
                if(child.state()!=FlowChainService.State.READY && child.state()!=FlowChainService.State.ACCEPTED)yield waiting(child.id(),"正在补齐契约、参数和预期");
                var candidate=chainCandidate(s,child);
                yield new Result(true,false,child.id(),"链路配置补全完成，源码证据与剩余问题已保存，请审阅",chainArtifact(task,child),candidate);
            }
            case CHECK_FLOW -> {
                try {validator.validateFlow(flow(s));yield done(task,"CHECK","静态检查",Map.of("valid",true,"message","静态检查通过；尚未证明实际业务运行通过"),"静态检查通过，实际运行尚未验证");}
                catch(IllegalArgumentException e) {yield new Result(true,true,null,e.getMessage(),artifact(task,"CHECK","静态检查",Map.of("valid",false,"message",e.getMessage())),null);}
            }
            case GENERATE_CASES -> {
                if(c.flowId()==null || c.flowRevision()==null || s.draft!=null && (s.baseline==null || !canonical(s.draft.flow()).equals(canonical(s.baseline)))) {
                    require(c.repository()!=null,"请先选择仓库版本，或选择已确认链路");
                    var taskContext=new LinkedHashMap<String,Object>();
                    taskContext.put("currentFlow",s.draft==null?s.baseline:s.draft.flow());
                    taskContext.put("history",s.messages.stream().skip(Math.max(0,s.messages.size()-8)).map(m->Map.of("role",m.role(),"content",m.content().substring(0,Math.min(2500,m.content().length())))).toList());
                    taskContext.put("memories",turn.recalledMemories);
                    var previous=s.artifacts.stream().filter(a->task.id.equals(a.id()) && "CASES".equals(a.kind())).findFirst()
                            .map(a->read(canonical(a.data()),ApiTestPlanningService.Result.class)).orElse(null);
                    var design=apiTestPlanning.generate(c.repository(),turn.goal,c.model(),turn.documents,taskContext,previous,
                            update->progress.accept(artifact(task,"CASES","API 测试设计",update)));
                    yield new Result(true,design.testItems().isEmpty(),null,design.reply(),artifact(task,"CASES","API 测试设计",design),null);
                }
                var base=flow(s);var revision=knowledge.flow(base.flowId(),base.revision());
                require("CONFIRMED".equals(revision.status()) && canonical(base).equals(canonical(revision.definition())),"请先审阅并确认当前链路版本，再扩展测试覆盖");
                String point=c.testPointId()!=null?c.testPointId():base.testPoints().size()==1?base.testPoints().getFirst().id():null;
                require(point!=null,"此链路有多个测试点，请在上下文中选择基础测试点");
                var child=task.childId==null?cases.create(new TaskRequest(task.id,base.flowId(),base.revision(),point,List.of(Strategy.RULE,Strategy.MODEL),List.of(),20,goal,c.model(),null,
                        new ProbeConfig(ProbeMode.OFF,null,null,null,null)),"agent-workspace"):cases.get(task.childId);
                if("PENDING".equals(task.state) && "FAILED".equals(child.state()) && !"TASK_TIMEOUT".equals(child.errorCode())) {
                    child=cases.resume(child.id());yield waiting(child.id(),"已从用例生成检查点继续");
                }
                if(Set.of("QUEUED","RUNNING").contains(child.state()))yield waiting(child.id(),"正在规划测试意图、构建候选并检查依据");
                yield new Result(true,!"READY".equals(child.state()),child.id(),"测试覆盖候选已保存："+child.candidates().size()+" 项；本轮未发送业务探测请求",
                        artifact(task,"CASES","测试覆盖候选",Map.of("taskId",child.id(),"flowId",child.flowId(),"flowRevision",child.flowRevision(),"state",child.state(),"questions",child.questions(),"candidates",child.candidates())),null);
            }
            case RUN_SCENARIO -> {
                require(task.executionApproved && task.executionProfile!=null,"本次业务执行尚未获准");
                require(Objects.equals(task.executionScenarioId,c.scenarioId()),"执行场景已变化");
                var run=task.childId==null?execution.run(task.executionScenarioId,task.executionProfile,300,"agent:"+task.id):runs.findById(task.childId).orElseThrow();
                if(Set.of("QUEUED","RUNNING").contains(run.state))yield waiting(run.id,"正在执行选定场景");
                yield new Result(true,false,run.id,"运行结束："+run.verdict,artifact(task,"RUN","测试运行",runSummary(run)),null);
            }
            case OBSERVE_RUN -> {
                var run=observedRun(turn);require(!Set.of("QUEUED","RUNNING").contains(run.state),"运行尚未结束，请等待执行完成");
                yield done(task,"OBSERVATION","运行观察",runSummary(run),"观察结果："+run.verdict+"。结论来自执行器，未修改断言或原始结果。");
            }
            case DIAGNOSE_RUN -> {
                var run=observedRun(turn);var result=triage.triage(run.id,c.model(),goal);
                yield done(task,"DIAGNOSIS","运行诊断",result,result.triage().summary());
            }
            case ANALYZE_REPOSITORY -> {
                var request=analysisRequest(c,goal);var view=task.childId==null?analysis.get(request):analysis.task(task.childId).analysis();
                boolean retryFailed=task.attempt>0 && view!=null && Set.of("FAILED","CANCELLED").contains(view.state());
                if(task.childId==null && (view==null || !Objects.equals(view.request().goal(),goal) || retryFailed)) {
                    require(view==null || !RepositoryAnalysisService.active(view.state()),"当前版本有其他目标的分析正在运行，请在任务历史查看，结束后再重试本轮目标");
                    // Retrying the same failed goal resumes from its checkpoints; a new or changed goal starts over.
                    boolean resume=retryFailed && "FAILED".equals(view.state()) && Objects.equals(view.request().goal(),goal);
                    view=analysis.start(new RepositoryAnalysisService.Request(request.repositoryKey(),request.branch(),request.commitId(),null,request.model(),!resume,goal));
                    // A concurrent start may return another active task. Never attach its result to this goal.
                    require(Objects.equals(view.request().goal(),goal),"当前版本的分析目标已变更，请在任务历史查看后重试本轮目标");
                }
                if("FAILED".equals(view.state()) || "CANCELLED".equals(view.state()))yield new Result(true,true,view.taskId(),"仓库背景分析未完成，请检查分析任务",artifact(task,"REPOSITORY","仓库背景",Map.of("taskId",view.taskId(),"state",view.state())),null);
                if(!"READY".equals(view.state()))yield waiting(view.taskId(),"正在分析仓库背景");
                yield new Result(true,false,view.taskId(),"仓库背景分析完成，需在任务历史中审阅并采用后作为业务依据",artifact(task,"REPOSITORY","仓库背景",Map.of("taskId",view.taskId(),"report",view.report(),"warnings",view.warnings())),null);
            }
            case QUERY_REPOSITORY -> {
                var result=chat.chat(new RepositoryKnowledgeChat.Request(analysisRequest(c,goal),null,goal,List.of()));
                yield done(task,"KNOWLEDGE","仓库背景回答",result,result.answer());
            }
        };
    }
    static String executionGoal(Turn turn,Task task) {
        String goal=turn.skill!=null && !turn.skill.execution().workflow().isEmpty()?turn.goal:task.plan.goal();
        if(turn.skill==null)return goal;
        int limit=Set.of(Action.ANALYZE_REPOSITORY,Action.QUERY_REPOSITORY).contains(task.plan.action())?6000:12000;
        String guidance="\n\n验收要求："+turn.skill.execution().acceptanceCriteria()+"\n技能执行说明：\n"+turn.skill.guidance(goal);
        int remaining=limit-goal.length();
        if(remaining<=0)return goal;
        return goal+guidance.substring(0,Math.min(remaining,guidance.length()));
    }
    private BusinessTestRun observedRun(Turn turn) {
        String id=turn.tasks.stream().filter(t->t.plan.action()==Action.RUN_SCENARIO && t.childId!=null).map(t->t.childId).reduce((a,b)->b).orElse(turn.context.runId());
        require(id!=null && !id.isBlank(),"请选择需要观察或诊断的运行记录");return runs.findById(id).orElseThrow(()->new IllegalArgumentException("运行记录不存在"));
    }
    private Map<String,Object> runSummary(BusinessTestRun run) {
        var map=new LinkedHashMap<String,Object>();map.put("runId",run.id);map.put("scenarioId",run.scenarioId);map.put("state",run.state);map.put("verdict",run.verdict);
        map.put("error",run.error);map.put("finishedAt",run.finishedAt==null?null:run.finishedAt.toString());
        if(run.reportJson!=null) {
            var report=read(run.reportJson,JmeterProcessExecutor.Result.class);
            map.put("executionComplete",report.executionComplete());map.put("cleanupStatus",report.cleanupStatus());map.put("calls",report.calls());
        }
        return map;
    }
    private RepositoryAnalysisService.Request analysisRequest(Context c,String goal) {
        require(c.repository()!=null,"请选择仓库及代码版本");var r=c.repository();AgentWorkspaceStore.memoryScope(c);
        return new RepositoryAnalysisService.Request(r.repositoryKey(),r.branch(),r.commitId(),null,c.model(),false,goal);
    }
    private static Artifact artifact(Task task,String kind,String title,Object data) {return new Artifact(task.id,kind,title,data,Instant.now().toString());}
    private static Result waiting(String id,String summary) {return new Result(false,false,id,summary,null,null);}
    private static Result done(Task task,String kind,String title,Object data,String summary) {return new Result(true,false,task.childId,summary,artifact(task,kind,title,data),null);}
}
