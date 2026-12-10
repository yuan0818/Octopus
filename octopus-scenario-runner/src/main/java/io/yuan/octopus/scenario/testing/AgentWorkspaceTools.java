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
    public record Result(boolean done,boolean needsInput,String childId,String summary,Artifact artifact,OrderedFlowPlanningService.Candidate draft,List<OrderedFlowPlanningService.Candidate> drafts) {
        public Result(boolean done,boolean needsInput,String childId,String summary,Artifact artifact,OrderedFlowPlanningService.Candidate draft) {this(done,needsInput,childId,summary,artifact,draft,null);}
    }
    @org.springframework.beans.factory.annotation.Autowired
    DesignedCaseCompiler designedCases;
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
    @org.springframework.beans.factory.annotation.Autowired
    ProjectContextService projectContexts;
    @org.springframework.beans.factory.annotation.Autowired
    ApiDocumentationService documentation;
    @org.springframework.beans.factory.annotation.Autowired
    FlowContractService contracts;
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
    public Context focus(Context c,String goal) {
        var scope=RepositoryPlanningContext.focus(catalog,c.repository(),goal);
        return new Context(scope,c.flowId(),c.flowRevision(),c.scenarioId(),c.runId(),c.environment(),c.model(),c.testPointId(),c.baseCommitId(),c.reviewTarget());
    }
    public Flow flow(Session s) {
        var f=s.draft==null?s.baseline:s.draft.flow();require(f!=null && !f.nodes().isEmpty(),"请先选择已有链路或规划新的链路");return f;
    }
    public record RecoveredChain(String turnId,String taskId,FlowChainService.View child,String draftHash) {}
    /** A child may finish after it was resumed from the professional task page. */
    public RecoveredChain recoveredChain(Session s) {
        if(s.draft==null || s.archived || s.drafts!=null && !s.drafts.isEmpty() || AgentWorkspaceService.working(s.current()))return null;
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
            // Generation may append reviewable test points after filling. Confirm only the unchanged
            // filled structure and original oracles; never accept a stale child after manual edits.
            if(child.state()==FlowChainService.State.READY && containsFilledFlow(draft,atRevision(child.candidate(),draft.revision())))
                chains.confirm(child.id(),new FlowChainService.Confirm(hash(child.original()),hash(child.candidate())));
        }
    }
    static boolean containsFilledFlow(Flow draft,Flow filled) {
        var originalPoints=new Flow(draft.flowId(),draft.revision(),draft.name(),draft.initialContext(),draft.nodes(),draft.dependencies(),draft.stateModels(),filled.testPoints(),draft.steps(),draft.cleanup());
        return canonical(originalPoints).equals(canonical(filled)) && filled.testPoints().stream().allMatch(point->
                draft.testPoints().stream().anyMatch(current->current.id().equals(point.id()) && canonical(current).equals(canonical(point))));
    }
    public List<AgentWorkspaceModel.Memory> projectFacts(Context c) {
        if(c.repository()==null || analysis==null)return List.of();
        var r=c.repository();var view=analysis.reference(r.repositoryKey(),r.branch(),r.commitId(),c.environment());
        if(view==null || view.report()==null || view.report().rules()==null)return List.of();
        var facts=new ArrayList<>(view.report().rules().stream().filter(rule->rule.evidenceIds()!=null && !rule.evidenceIds().isEmpty()).limit(12).map(rule->
            new AgentWorkspaceModel.Memory(UUID.nameUUIDFromBytes((view.taskId()+canonical(rule)).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),
                canonical(Map.of("title",rule.title(),"description",rule.description(),"uncertainties",rule.uncertainties()==null?List.of():rule.uncertainties())),
                new Context(r,null,null,null,null,c.environment(),null),"repository-analysis",view.taskId(),"CONFIRMED",view.updatedAt(),null,"VERSION","SOURCE_FACT",rule.evidenceIds())).toList());
        var questions=RepositoryQuestions.questions(view);
        if(!questions.isEmpty()) {
            String content=canonical(RepositoryQuestions.context(view));
            facts.add(new AgentWorkspaceModel.Memory(UUID.nameUUIDFromBytes(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),
                content,new Context(r,null,null,null,null,null,null),"repository-analysis",view.taskId(),"CONFIRMED",
                questions.stream().filter(q->q.reply()!=null).map(q->q.reply().updatedAt()).max(String::compareTo).orElse(view.updatedAt()),
                null,"VERSION","USER_BACKGROUND",questions.stream().map(RepositoryQuestions.Question::id).toList()));
        }
        return List.copyOf(facts);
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
            case ASSESS_TEST_COVERAGE -> precision.assess(s,turn,task,progress);
            case FILL_TEST_GAPS -> precision.fill(s,turn,task);
            case GENERATE_API_DOCS -> prepareDocumentation(s,turn,task,progress);
            case DESIGN_CASES -> designCases(s,turn,task,progress);
            case PLAN_FLOW -> {
                Flow base=s.draft==null?s.baseline:s.draft.flow();if(base!=null && base.nodes().isEmpty())base=null;
                var history=WorkspaceMemory.history(s,turn).stream().filter(m->!Objects.equals(m.turnId(),turn.id))
                        .map(m->new OrderedFlowPlanningService.Message(m.role(),m.content())).toList();
                var refs=c.repository()==null && base!=null?base.nodes().stream().map(FlowNode::operationRef).distinct().toList():List.<String>of();
                var request=new OrderedFlowPlanningService.Request(goal,refs,c.model(),history,turn.documents,s.draft==null?null:s.draft.plan(),c.repository());
                var design=s.artifacts.stream().filter(a->turn.tasks.stream().anyMatch(t->t.plan.action()==Action.DESIGN_CASES && t.id.equals(a.id())))
                        .reduce((a,b)->b).map(Artifact::data).orElse(null);
                if(design!=null && WorkspaceCaseGeneration.unified(turn.skill) && designedCases!=null) {
                    var structured=read(design,ApiTestPlanningService.Result.class);
                    var bundle=DatastoreDesign.required(structured)?designedCases.compile(structured,c.model(),c.environment()):designedCases.compile(structured,c.model());
                    yield new Result(true,bundle.isEmpty(),null,"按测试设计生成 "+bundle.size()+" 份独立流程草稿",artifact(task,"FLOW","测试设计与独立用例",delivery(bundle,structured)),bundle.isEmpty()?null:bundle.getFirst(),bundle);
                }
                var candidate=design==null?planning.generate(request,base,turn.recalledMemories):planning.generate(request,base,turn.recalledMemories,design);
                yield new Result(true,candidate.flow().nodes().isEmpty(),null,Objects.toString(candidate.plan().reply(),"已生成链路草稿，请审阅变更"),
                        artifact(task,"FLOW","链路规划",Map.of("changes",AgentFlowEvolution.changes(base,candidate.flow()),"questions",candidate.plan().questions())),candidate.flow().nodes().isEmpty()?null:candidate);
            }
            case FILL_FLOW -> {
                if(turn.drafts!=null && !turn.drafts.isEmpty())yield fillDesignedCases(s,turn,task,goal);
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
                if(turn.drafts!=null && !turn.drafts.isEmpty()) {
                    var result=delivery(s.drafts,currentDesign(s,turn));
                    yield new Result(true,false,null,"已校验每项设计的执行范围、预期与参数；交付状态："+result.get("state"),artifact(task,"CHECK","用例集合校验",result),null);
                }
                var inspection=validator.inspect(flow(s));
                String message=inspection.valid()?"静态检查通过；实际运行尚未验证":"执行前仍需修复："+inspection.issues().getFirst().message();
                yield new Result(true,!inspection.valid() && !WorkspaceCaseGeneration.unified(turn.skill),null,message,
                        artifact(task,"CHECK","静态检查",Map.of("valid",inspection.valid(),"message",message,"issues",inspection.issues(),"reviewRequired",!inspection.valid())),null);
            }
            case GENERATE_CASES -> {
                if(turn.drafts!=null && !turn.drafts.isEmpty() && WorkspaceCaseGeneration.unified(turn.skill))
                    yield new Result(true,false,null,"已保留各独立设计用例，未重复生成正常候选；尚未执行",artifact(task,"CASES","待审阅用例集合",delivery(s.drafts,currentDesign(s,turn))),null);
                if(WorkspaceCaseGeneration.unified(turn.skill))yield generateDraftCases(s,turn,task,goal);
                if(c.flowId()==null || c.flowRevision()==null || s.draft!=null && (s.baseline==null || !canonical(s.draft.flow()).equals(canonical(s.baseline)))) {
                    yield designCases(s,turn,task,progress);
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
    private Result designCases(Session s,Turn turn,Task task,java.util.function.Consumer<Artifact> progress) {
        var c=turn.context;
        require(c.repository()!=null,"请先选择仓库版本，或选择已确认链路");
        var taskContext=new LinkedHashMap<String,Object>();
        taskContext.put("structuredCaseDesign",WorkspaceCaseGeneration.unified(turn.skill));
        taskContext.put("currentFlow",s.draft==null?s.baseline:s.draft.flow());
        taskContext.put("memory",WorkspaceMemory.forTask(s,turn));
        taskContext.put("runtimeContext",WorkspaceMemory.runtime(s,turn));
        if(c.environment()!=null && !c.environment().isBlank()) {
            var modules=c.repository().modulePaths();
            if(modules==null || modules.isEmpty())modules=catalog.scope(c.repository().repositoryKey()).modules().stream()
                    .filter(m->m.branches().contains(c.repository().branch())).map(RepositoryCatalogClient.Module::modulePath).distinct().toList();
            var backgrounds=new ArrayList<Map<String,Object>>();
            backgrounds.add(projectContexts.modelContext(c.repository().repositoryKey(),"",c.environment()));
            for(String module:modules)if(!module.isEmpty())backgrounds.add(projectContexts.modelContext(c.repository().repositoryKey(),module,c.environment()));
            taskContext.put("environment",c.environment());taskContext.put("configuredContexts",backgrounds);
        }
        s.artifacts.stream().filter(a->"API_DOCUMENTATION".equals(a.kind()) && turn.tasks.stream().anyMatch(t->t.id.equals(a.id())))
                .reduce((a,b)->b).ifPresent(a->{
                    Object digest=a.data() instanceof Map<?,?> map?map.get("digest"):null;
                    if(digest instanceof String value) {
                        var report=documentation.document(value).exploration();
                        if(report!=null && report.scope()!=null && Objects.equals(report.scope().repositoryKey(),c.repository().repositoryKey()) && Objects.equals(report.scope().branch(),c.repository().branch()) && Objects.equals(report.scope().commitId(),c.repository().commitId()))
                            taskContext.put("apiDocumentationExploration",report);
                    }
                });
        var previous=s.artifacts.stream().filter(a->task.id.equals(a.id()) && "CASES".equals(a.kind())).findFirst()
                .map(a->read(canonical(a.data()),ApiTestPlanningService.Result.class)).orElse(null);
        var design=apiTestPlanning.generate(c.repository(),turn.goal,c.model(),turn.documents,taskContext,previous,
                update->progress.accept(artifact(task,"CASES","API 测试设计",update)));
        return new Result(true,design.testItems().isEmpty(),null,design.reply(),artifact(task,"CASES","API 测试设计",design),null);
    }
    @org.springframework.beans.factory.annotation.Autowired private PrecisionTestWorkflow precision;
    PrecisionSelection preparePrecisionSelection(Session s,Turn turn) {return precision.freeze(s,turn);}
    private Result prepareDocumentation(Session session, Turn turn, Task task, java.util.function.Consumer<Artifact> progress) {
        var base = session.draft == null ? session.baseline : session.draft.flow();
        boolean prepareFlow = WorkspaceCaseGeneration.unified(turn.skill) && base != null && !base.nodes().isEmpty()
                && turn.tasks.stream().noneMatch(t -> t.plan.action() == Action.PLAN_FLOW);
        if (prepareFlow && turn.context.repository() != null) {
            var target = turn.context.repository();
            var projects = catalog.scope(target.repositoryKey()).modules().stream().map(RepositoryCatalogClient.Module::projectId).toList();
            for (var node : base.nodes()) for (var impl : knowledge.operation(node.operationRef()).implementations()) if (projects.contains(impl.projectId()))
                require(target.branch().equals(impl.branch()) && target.commitId().equals(impl.commitId()), "已有链路引用的 API 与目标提交不同，请先生成适配目标版本的链路用例");
        }
        var scope = prepareFlow ? null : turn.context.repository();
        var refs = scope == null && base != null ? base.nodes().stream().map(FlowNode::operationRef).distinct().toList() : List.<String>of();
        var explorationCheckpoint=session.artifacts.stream().filter(a->a.id().equals(task.id) && "API_DOCUMENTATION".equals(a.kind()))
                .map(a->GSON.toJsonTree(a.data())).filter(j->j.isJsonObject() && j.getAsJsonObject().has("exploration"))
                .map(j->GSON.fromJson(j.getAsJsonObject().get("exploration"),ApiDocumentationExploration.Report.class)).findFirst().orElse(null);
        var generated = documentation.generate(new ApiDocumentationService.GenerateRequest(scope, refs,turn.context.model(),PrecisionTestWorkflow.enabled(turn)?PrecisionTestWorkflow.goal(session,turn):executionGoal(turn,task),turn.context.repository(),WorkspaceCaseGeneration.unified(turn.skill) || PrecisionTestWorkflow.enabled(turn) && "STATIC_GRAPH".equals(PrecisionTestWorkflow.impact(session,turn).codeImpact().get("coverage"))),
                count -> progress.accept(artifact(task,"API_DOCUMENTATION","API 文档",Map.of("state","READING","completedApis",count))),
                report -> progress.accept(artifact(task,"API_DOCUMENTATION","API 文档",Map.of("state","EXPLORING","exploration",report))),explorationCheckpoint);
        long partial = generated.entries().stream().filter(e -> "PARTIAL".equals(e.status())).count();
        long unresolved=generated.entries().stream().filter(e->e.failure()!=null).count();
        long available=generated.entries().size()-unresolved;
        var data = new LinkedHashMap<String,Object>(); data.put("state","READY"); data.put("digest",generated.digest());
        data.put("scope",generated.scope()); data.put("apiCount",available); data.put("partialCount",partial);data.put("unresolvedCount",unresolved);
        data.put("issues",generated.entries().stream().filter(e->e.failure()!=null).map(ApiDocumentationService.Entry::failure).toList());
        if(generated.exploration()!=null){data.put("explorationState",generated.exploration().state());data.put("exploration",generated.exploration());}
        boolean continuing=generated.exploration()!=null && "PAUSED".equals(generated.exploration().state());
        var warnings=new ArrayList<>(generated.warnings());
        data.put("warnings",warnings); data.put("analyzerRevision",generated.analyzerRevision());
        // Discover and preserve contracts before adapting a draft. One unavailable API must not
        // prevent the investigator from reading the rest of the repository.
        FlowContractService.Prepared prepared=null;
        if(prepareFlow && unresolved==0 && !continuing) {
            try {prepared=contracts.prepare(base);}
            catch(IllegalArgumentException | FlowFailure error) {
                if(Thread.currentThread().isInterrupted())throw error;
                warnings.add("文档已保存，当前草稿契约尚未更新："+error.getMessage());
                data.put("flowContractIssue",SourceToolIssue.describe(error,"flow"));
            }
        }
        OrderedFlowPlanningService.Candidate candidate = null;
        if (prepared != null && !canonical(prepared.flow()).equals(canonical(base))) {
            var prior = session.draft;
            var plan = prior == null ? new OrderedFlowPlanningService.Plan(base.name(),List.of(),List.of(),prepared.warnings(),"已更新草稿引用的 API 契约，保留参数与断言") : prior.plan();
            candidate = new OrderedFlowPlanningService.Candidate(prepared.flow(),plan,turn.context.model(),prepared.operations().stream().map(Operation::ref).toList(),hash(prepared.operations()),prepared.operations(),prior == null ? null : prior.repository());
        }
        return new Result(!continuing,!continuing && available==0,null,"已检查并保存 " + available + " 个 API 的版本化文档"
                + (unresolved==0?"":"，另有 "+unresolved+" 个接口缺少可用契约，已隔离并保留补查原因") + (partial == 0 ? "" : "，其中 " + partial + " 个包含明确标记的解析缺口")
                + (generated.exploration()!=null && !"COMPLETE".equals(generated.exploration().state())?"；跨模块探索尚有未解析项，详见文档记录":""),
                artifact(task,"API_DOCUMENTATION","API 文档",data),candidate);
    }

    private ApiTestPlanningService.Result currentDesign(Session s,Turn turn) {
        return s.artifacts.stream().filter(a->turn.tasks.stream().anyMatch(t->t.plan.action()==Action.DESIGN_CASES && t.id.equals(a.id())))
                .reduce((a,b)->b).map(a->read(a.data(),ApiTestPlanningService.Result.class)).orElse(null);
    }
    private Map<String,Object> delivery(List<OrderedFlowPlanningService.Candidate> bundle,ApiTestPlanningService.Result design) {
        var rows=new ArrayList<Map<String,Object>>();var covered=new HashSet<String>();int valid=0;
        for(var candidate:bundle) {
            var flow=candidate.flow();var check=validator.inspect(flow);var point=flow.testPoints().getFirst();
            String designId=point.design()==null?point.id():point.design().designItemId();covered.add(designId);
            boolean ready=check.valid() && candidate.plan().questions().isEmpty();if(ready)valid++;
            rows.add(Map.of("designItemId",designId,"title",flow.name(),"flowId",flow.flowId(),"state",ready?"REVIEWABLE":"NEEDS_INPUT",
                    "issues",check.issues(),"questions",candidate.plan().questions(),"preconditions",point.design()==null?List.of():point.design().preconditions()));
        }
        if(design!=null)for(var item:design.testItems())if(!covered.contains(item.id()))rows.add(Map.of("designItemId",item.id(),"title",item.title(),"state","NOT_AUTOMATED","questions",item.missing(),"automation",item.automation()));
        return Map.of("format","CASE_SET","state",valid==rows.size() && valid>0?"COMPLETE":"PARTIAL","total",rows.size(),"reviewable",valid,"executed",false,"cases",rows);
    }
    private Result fillDesignedCases(Session s,Turn turn,Task task,String goal) {
        if(task.childId==null) {
            var target=s.drafts.stream().filter(d->!validator.inspect(d.flow()).valid()).findFirst();
            if(target.isEmpty())return new Result(true,false,null,"各项设计已经具备独立参数与预期，静态检查通过，尚未执行",artifact(task,"CHAIN","用例参数与预期",delivery(s.drafts,currentDesign(s,turn))),null);
            require(turn.context.environment()!=null && !turn.context.environment().isBlank(),"补全用例前请选择环境");
            var child=chains.create(new FlowChainService.Request(task.id.replace("-","")+target.get().flow().flowId().substring(7),target.get().flow(),turn.context.environment(),goal,turn.context.model(),Map.of(),AgentEvidenceService.latest(s,turn.context.repository())));
            return waiting(child.id(),"正在补全独立用例："+target.get().flow().name());
        }
        var child=chains.get(task.childId);
        if("PENDING".equals(task.state) && Set.of(FlowChainService.State.FAILED,FlowChainService.State.PAUSED).contains(child.state())) {chains.resume(child.id());return waiting(child.id(),"恢复当前用例补全，保留其他用例");}
        if(Set.of(FlowChainService.State.FAILED,FlowChainService.State.CANCELLED,FlowChainService.State.PAUSED).contains(child.state()))return new Result(true,true,child.id(),Objects.toString(child.error(),"当前用例未补全"),chainArtifact(task,child),null);
        if(child.state()!=FlowChainService.State.READY && child.state()!=FlowChainService.State.ACCEPTED)return waiting(child.id(),"正在补全当前用例");
        var prior=s.drafts.stream().filter(d->d.flow().flowId().equals(child.original().flowId())).findFirst().orElseThrow();
        var view=new Session();view.draft=prior;
        var next=chainCandidate(view,child);CaseDesign.validateTrace(next.flow());
        var bundle=s.drafts.stream().map(d->d.flow().flowId().equals(next.flow().flowId())?next:d).toList();
        boolean valid=validator.inspect(next.flow()).valid();
        return new Result(!valid,!valid,null,valid?"当前用例补全完成，继续检查其他设计":"当前用例仍有静态缺口，保留全部草稿",chainArtifact(task,child),bundle.getFirst(),bundle);
    }

    private Result generateDraftCases(Session s,Turn turn,Task task,String goal) {
        var base=flow(s);var c=turn.context;
        require(!base.testPoints().isEmpty(),"流程缺少基础测试点，请先补充测试目标");
        String point=c.testPointId()!=null?c.testPointId():base.testPoints().getFirst().id();
        require(base.testPoints().stream().anyMatch(p->p.id().equals(point)),"选定的基础测试点不在当前草稿中");
        var request=new TaskRequest(task.id,base.flowId(),base.revision(),point,List.of(Strategy.RULE,Strategy.MODEL),List.of(),20,
                goal.substring(0,Math.min(4000,goal.length())),c.model(),null,new ProbeConfig(ProbeMode.OFF,null,null,null,null));
        var child=task.childId==null?cases.createDraft(request,base,"agent-workspace"):cases.get(task.childId);
        if("PENDING".equals(task.state) && "FAILED".equals(child.state()) && !"TASK_TIMEOUT".equals(child.errorCode())) {
            child=cases.resume(child.id());return waiting(child.id(),"已从用例生成检查点继续");
        }
        if(Set.of("QUEUED","RUNNING").contains(child.state()))return waiting(child.id(),"正在根据当前草稿生成测试候选并检查依据");
        if(!Set.of("READY","NEEDS_INPUT").contains(child.state()))return new Result(true,true,child.id(),
                Objects.toString(child.error(),"用例生成尚未完成"),artifact(task,"CASES","测试覆盖候选",Map.of("taskId",child.id(),"draft",true,"result",child)),null);
        var questions=new LinkedHashSet<String>(child.questions());
        if(c.environment()==null || c.environment().isBlank())questions.add("尚未选择环境；运行前需补齐环境、凭据和测试数据，并校验参数与预期");
        var points=new ArrayList<>(base.testPoints());
        var ready=child.candidates().stream().filter(candidate->"READY_FOR_REVIEW".equals(candidate.status())).map(CaseGenerationService.CandidateView::intentId).toList();
        if(!ready.isEmpty())for(var incoming:cases.apply(child.id(),new CaseGenerationService.ApplyRequest(ready,Map.of(),null)).points()) {
            var current=new Flow(base.flowId(),base.revision(),base.name(),base.initialContext(),base.nodes(),base.dependencies(),base.stateModels(),points,base.steps(),base.cleanup());
            var match=CaseLibraryPolicy.match(current,incoming);
            if("NEW".equals(match.action()))points.add(incoming);
            else if(!"DUPLICATE".equals(match.action()))questions.add("候选「"+incoming.title()+"」与已有用例重合，保留原配置，请在候选详情中比较后采纳");
        }
        for(var candidate:child.candidates())if(!"READY_FOR_REVIEW".equals(candidate.status()))
            questions.add("候选「"+candidate.title()+"」待补齐："+String.join("；",candidate.reasons()));
        var next=new Flow(base.flowId(),base.revision(),base.name(),base.initialContext(),base.nodes(),base.dependencies(),base.stateModels(),points,base.steps(),base.cleanup());
        var prior=s.draft;
        if(prior!=null)questions.addAll(prior.plan().questions());
        var plan=new OrderedFlowPlanningService.Plan(next.name(),prior==null?List.of():prior.plan().steps(),prior==null?List.of():prior.plan().assumptions(),List.copyOf(questions),"用例草稿已生成，等待审阅与保存；尚未执行测试");
        var candidate=new OrderedFlowPlanningService.Candidate(next,plan,c.model(),prior==null?List.of():prior.searchedOperationRefs(),prior==null?null:prior.catalogHash(),prior==null?List.of():prior.operations(),prior==null?null:prior.repository());
        return new Result(true,false,child.id(),"生成 "+child.candidates().size()+" 项候选，"+(points.size()-base.testPoints().size())+" 项已加入待审阅草稿；其余缺口保留在候选中，尚未执行测试",
                artifact(task,"CASES","测试覆盖候选",Map.of("taskId",child.id(),"flowId",child.flowId(),"flowRevision",child.flowRevision(),"state",child.state(),"questions",List.copyOf(questions),"candidates",child.candidates(),"draft",true)),candidate);
    }

    static String executionGoal(Turn turn,Task task) {
        String goal=turn.skill!=null && !turn.skill.execution().workflow().isEmpty()?turn.goal:task.plan.goal();
        if (Set.of(Action.DESIGN_CASES, Action.PLAN_FLOW, Action.FILL_FLOW, Action.GENERATE_CASES, Action.CHECK_FLOW).contains(task.plan.action())
                && turn.goal != null && !turn.goal.isBlank() && !turn.goal.equals(goal))
            goal = "用户完整目标：\n" + turn.goal + "\n\n当前子任务：\n" + goal;
        String remembered=WorkspaceMemory.guidance(turn);
        require(goal.length()+remembered.length()<=12000,"目标与记忆超过子任务输入限制，请缩小任务范围；不会静默删除约束");
        goal+=remembered;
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
