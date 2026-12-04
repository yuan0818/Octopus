package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.SourceExploration.Options;
import org.springframework.stereotype.Service;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Read-only investigation; completion is decided by evidence coverage, not a model's DONE alone. */
@Service
public class ApiDocumentationExploration {
    static final List<String> AREAS=List.of("IMPLEMENTATION","REGISTRATION","ROUTING","ORDER","ACTIVATION","ERROR_HANDLING");
    static final int SLICE_READS=24, TOTAL_READS=96;
    public record Finding(String title,String description,String condition,List<String> operationRefs,List<String> evidenceIds) {}
    public record Check(String area,String state,String explanation,List<String> evidenceIds,String gapKind,List<String> continuationIds) {
        public Check(String area,String state,String explanation,List<String> evidenceIds){this(area,state,explanation,evidenceIds,null,List.of());}
    }
    public record Decision(String action,Options exploration,String reply,List<Finding> findings,List<String> questions,
                           List<String> operationRefs,List<Check> checks,List<io.yuan.octopus.infra.common.SourceExploration.Call> calls) {
        public Decision(String action,Options exploration,String reply,List<Finding> findings,List<String> questions,List<String> operationRefs,List<Check> checks) {this(action,exploration,reply,findings,questions,operationRefs,checks,List.of());}
        public Decision(String action,Options exploration,String reply,List<Finding> findings,List<String> questions) {
            this(action,exploration,reply,findings,questions,List.of(),List.of());
        }
    }
    public record Report(String state,String summary,RepositoryPlanningContext.Scope scope,List<Finding> findings,List<String> questions,
                         List<RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads,List<Check> checks,List<ExplorationAgenda.Gap> pendingExploration) {
        public Report(String state,String summary,RepositoryPlanningContext.Scope scope,List<Finding> findings,List<String> questions,List<RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads,List<Check> checks) {
            this(state,summary,scope,findings,questions,sources,reads,checks,ExplorationAgenda.pending(reads));
        }
        public Report(String state,String summary,RepositoryPlanningContext.Scope scope,List<Finding> findings,List<String> questions,
                      List<RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads) {
            this(state,summary,scope,findings,questions,sources,reads,List.of());
        }
    }
    @org.springframework.beans.factory.annotation.Value("${scenario.testing.investigation-context-tokens:0}") private int contextTokens;
    private final RepositoryCatalogClient catalog;private final FlowModelClient model;
    public ApiDocumentationExploration(RepositoryCatalogClient catalog,FlowModelClient model){this.catalog=catalog;this.model=model;}
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel) {
        return investigate(scope,operations,goal,selectedModel,r->{});
    }
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel,java.util.function.Consumer<Report> progress) {
        return investigate(scope,operations,goal,selectedModel,progress,null);
    }
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel,java.util.function.Consumer<Report> progress,Report checkpoint) {
        return investigate(scope,operations,goal,selectedModel,progress,checkpoint,List.of());
    }
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel,
                             java.util.function.Consumer<Report> progress,Report checkpoint,List<SourceToolIssue.Detail> contractGaps) {
        if(scope==null)return new Report("NOT_ANALYZED","未选择统一仓库版本",null,List.of(),List.of("跨模块探索需要明确仓库、分支与提交"),List.of(),List.of());
        var sources=new LinkedHashMap<String,RepositoryCatalogClient.SourceEvidence>();var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();
        var findings=new ArrayList<Finding>();var checks=new LinkedHashMap<String,Check>();
        int sliceEnd=0;
        try {
            int inputBudget=ApiTestPlanningService.investigationBudget(model.inputTokenBudget(selectedModel),contextTokens);
            var inventory=catalog.inventory(scope.repositoryKey(),scope.branch(),scope.commitId(),null);
            require(inventory!=null && scope.repositoryKey().equals(inventory.repositoryKey()) && scope.branch().equals(inventory.branch()) && scope.commitId().equals(inventory.commitId()),"源码目录版本不匹配");
            var projects=inventory.modules().stream().map(RepositoryCatalogClient.Module::projectId).collect(java.util.stream.Collectors.toSet());
            require(operations.stream().flatMap(o->o.implementations().stream()).allMatch(i->projects.contains(i.projectId()) && scope.branch().equals(i.branch()) && scope.commitId().equals(i.commitId())),"目标 API 与探索仓库版本不一致");
            var byRef=new LinkedHashMap<String,TestingModel.Operation>();operations.forEach(o->byRef.put(o.ref(),o));
            if(checkpoint!=null) {
                require(canonical(scope).equals(canonical(checkpoint.scope())),"探索检查点版本不一致");
                require(checkpoint.reads()!=null && checkpoint.reads().size()<=TOTAL_READS && checkpoint.reads().stream().mapToInt(RepositoryExplorationTools::cost).sum()<=TOTAL_READS && checkpoint.sources()!=null,"探索检查点格式无效");
                for(var source:checkpoint.sources())add(source,scope,inventory,projects,sources,inputBudget);
                reads.addAll(checkpoint.reads());
                if(checkpoint.findings()!=null)findings.addAll(checkpoint.findings());
                if(checkpoint.checks()!=null)checkpoint.checks().forEach(c->checks.put(c.area(),c));
                validateFindings(findings,byRef.keySet(),sources.keySet());validateChecks(checks.values(),sources.keySet());
            }
            sliceEnd=Math.min(TOTAL_READS,reads.stream().mapToInt(RepositoryExplorationTools::cost).sum()+SLICE_READS);
            var context=new LinkedHashMap<String,Object>();context.put("goal",Objects.toString(goal,"生成 API 文档"));context.put("repository",scope);
            context.put("repositoryOverview",RepositoryExplorationTools.overview(inventory));context.put("contractGaps",contractGaps);
            context.put("operations",operations.stream().map(o->Map.of("ref",o.ref(),"method",o.method(),"path",o.path(),"implementations",o.implementations())).toList());
            context.put("requiredCoverage",AREAS);context.put("contextTokenBudget",inputBudget);
            if(!reads.isEmpty())context.put("toolResult",reads.getLast().result());
            if(checkpoint!=null)context.put("unresolvedQuestions",checkpoint.questions());
            var stage=new ModelStage("API_DOCUMENTATION",reads);
            int corrections=0,initialReadCount=reads.size();var deadline=ModelDeadline.after(java.time.Duration.ofSeconds(900));
            for(int round=0;round<SLICE_READS+4;round++) {
                if(reads.size()>initialReadCount && RepositoryExplorationTools.stalled(reads))return partial(scope,findings,sources,reads,checks,"连续查询未带来新证据，请调整查询范围或补查路径后继续");
                progress.accept(report("EXPLORING","正在补查尚未确认的源码与适用条件",scope,findings,List.of(),sources,reads,checks));
                int remaining=Math.max(0,sliceEnd-reads.stream().mapToInt(RepositoryExplorationTools::cost).sum());
                context.put("remainingExploration",remaining);context.put("sources",List.copyOf(sources.values()));context.put("allowedEvidenceIds",sources.keySet());
                context.put("confirmedFindings",findings);context.put("coverage",List.copyOf(checks.values()));
                context.put("reads",reads.stream().map(r->Map.of("action",r.action(),"targets",r.targets(),"sourceCount",r.sourceCount())).toList());
                ApiTestPlanningService.fitContext(context);
                context.put("pendingExploration",ExplorationAgenda.pending(reads));
                var response=stage.call(()->model.apiDocumentationPlan(selectedModel,context,deadline.next(java.time.Duration.ofSeconds(240))));
                String action="";
                try {
                    Decision decision=stage.parse(response,Decision.class);
                    require(decision!=null && decision.action()!=null,"缺少探索动作");action=decision.action();
                    if(decision.findings()!=null && !decision.findings().isEmpty()) {
                        validateFindings(decision.findings(),byRef.keySet(),sources.keySet());
                        var merged=new LinkedHashSet<>(findings);merged.addAll(decision.findings());
                        require(merged.size()<=60,"规则数量超过预算");findings.clear();findings.addAll(merged);
                    }
                    if(decision.checks()!=null) {
                        validateChecks(decision.checks(),sources.keySet());decision.checks().forEach(c->checks.put(c.area(),c));
                    }
                    if(decision.action().equals("DONE")) {
                        require(decision.reply()!=null && decision.reply().length()<=4000 && decision.questions()!=null && decision.questions().size()<=30,"探索摘要格式不完整或超限");
                        var gaps=coverageGaps(checks,sources,reads);gaps.addAll(decision.questions());
                        if((sources.isEmpty() || !checks.keySet().containsAll(AREAS)) && remaining>0 && corrections++<2) {
                            context.put("correction",Map.of("code","COVERAGE_INCOMPLETE","gaps",gaps,"nextAction","继续补查；外部运行配置无法确定时标为 UNKNOWN，并在说明中保留条件"));
                            continue;
                        }
                        var relevant=checks.values().stream().filter(c->"UNKNOWN".equals(c.state()) && "SOURCE_CONTINUATION".equals(c.gapKind()) && c.continuationIds()!=null).flatMap(c->c.continuationIds().stream()).collect(java.util.stream.Collectors.toSet());
                        var pending=ExplorationAgenda.pending(reads).stream().filter(g->relevant.contains(g.id())).toList();
                        if(!pending.isEmpty()) {
                            if(remaining<=0)return report(sliceEnd<TOTAL_READS?"PAUSED":"PARTIAL","相关源码仍有待续读范围；已保留取证待办",scope,findings,gaps,sources,reads,checks);
                            var next=pending.getFirst();var output=RepositoryExplorationTools.attempt(catalog,scope,next.action(),next.options());
                            for(var source:output.sources())add(source,scope,inventory,projects,sources,inputBudget);
                            reads.add(new ApiTestPlanningService.ReadEvent(next.action(),List.of(Objects.toString(next.options().path(),"")),output.sources().size(),next.options(),output.feedback()));
                            context.put("toolResult",output.feedback());context.put("correction","已自动续读相关未完成查询，请依据新结果更新 UNKNOWN；已有充分依据时可结束，无需扫描无关范围。");stage.accepted();continue;
                        }
                        var result=report(gaps.isEmpty()?"COMPLETE":"PARTIAL",decision.reply(),scope,findings,gaps,sources,reads,checks);
                        progress.accept(result);return result;
                    }
                    if(remaining<=0)return report(sliceEnd<TOTAL_READS?"PAUSED":"PARTIAL","探索预算已用完；证据与未完成范围已保存",scope,findings,List.of("预算耗尽，源码探索尚未完成"),sources,reads,checks);
                    require(RepositoryExplorationTools.ACTIONS.contains(decision.action()) || "READ_API".equals(decision.action()),"未知源码探索动作");
                    List<String> targets;
                    RepositoryExplorationTools.Output output;
                    if("BATCH".equals(decision.action())) {
                        output=RepositoryExplorationTools.batch(catalog,scope,decision.calls(),remaining);
                        targets=decision.calls().stream().map(c->c.action()+":"+Objects.toString(c.options().path(),"")).toList();
                    } else if("READ_API".equals(decision.action())) {
                        require(decision.operationRefs()!=null && decision.operationRefs().size()==1 && byRef.containsKey(decision.operationRefs().getFirst()),"READ_API 请选择一个范围内 API");
                        var operation=byRef.get(decision.operationRefs().getFirst());targets=List.of(operation.ref());
                        output=readApi(operation);
                    } else {
                        require(decision.exploration()!=null,"源码工具缺少参数");
                        targets=List.of(Objects.toString(decision.exploration().path(),""));
                        if(repeated(reads,decision.action(),decision.exploration())) {
                            output=new RepositoryExplorationTools.Output(Map.of("status","NO_PROGRESS","message","相同查询已执行，请使用下一页、改变范围或补读证据"),List.of());
                        } else output=RepositoryExplorationTools.attempt(catalog,scope,decision.action(),decision.exploration());
                    }
                    for(var source:output.sources())add(source,scope,inventory,projects,sources,inputBudget);
                    reads.add(new ApiTestPlanningService.ReadEvent(decision.action(),targets,output.sources().size(),decision.exploration(),output.feedback()));
                    context.put("toolResult",output.feedback());context.remove("correction");stage.accepted();
                    progress.accept(report("EXPLORING","已保存本次取证结果",scope,findings,List.of(),sources,reads,checks));
                } catch(IllegalArgumentException | FlowFailure e) {
                    boolean retry=stage.repair(response,Decision.class,e,"DONE".equals(action)?"SEMANTIC":"TOOL_ARGUMENT",context);
                    progress.accept(report("PAUSED",e.getMessage(),scope,findings,List.of(),sources,reads,checks));if(!retry)throw e;
                }
            }
            return pausedIfBudget(partial(scope,findings,sources,reads,checks,"本段探索达到预算，已保存未完成的取证要求，可继续恢复"),sliceEnd);
        } catch(RuntimeException e) {
            if(Thread.currentThread().isInterrupted())throw e;
            return pausedIfBudget(partial(scope,findings,sources,reads,checks,"跨模块探索未完成："+Objects.toString(e.getMessage(),e.getClass().getSimpleName())),sliceEnd);
        }
    }
    private FlowModelClient.Response plan(String selectedModel,Map<String,Object> context,ModelDeadline deadline) {
        for(int attempt=0;;attempt++) {
            try {return model.apiDocumentationPlan(selectedModel,context,deadline.next(java.time.Duration.ofSeconds(240)));}
            catch(FlowFailure failure) {
                if(Thread.currentThread().isInterrupted() || attempt>=2 || !WorkspaceStagePolicy.retryable(failure))throw failure;
            }
        }
    }
    private RepositoryExplorationTools.Output readApi(TestingModel.Operation operation) {
        try {
            require(operation.implementations().size()==1,"接口必须关联唯一实现");
            var facts=catalog.contractSnapshot(operation.implementations().getFirst(),operation.method(),operation.path());
            return new RepositoryExplorationTools.Output(Map.of("status","OK","operationRef",operation.ref(),"contract",facts.context().contract()),facts.context().sources());
        } catch(IllegalArgumentException | FlowFailure e) {
            if(Thread.currentThread().isInterrupted())throw e;
            return new RepositoryExplorationTools.Output(Map.of("status","UNRESOLVED","issue",SourceToolIssue.describe(e,operation.ref())),List.of());
        }
    }
    static boolean repeated(List<ApiTestPlanningService.ReadEvent> reads,String action,Options options) {
        return !"READ_FILE".equals(action) && reads.stream().filter(r->r.action().equals(action) && canonical(r.options()).equals(canonical(options))).count()>=2;
    }
    private static void add(RepositoryCatalogClient.SourceEvidence source,RepositoryPlanningContext.Scope scope,RepositoryCatalogClient.Inventory inventory,Set<Long> projects,Map<String,RepositoryCatalogClient.SourceEvidence> sources,int inputBudget) {
        require(projects.contains(source.projectId()) && scope.commitId().equals(source.commitId()) && inventory.files().contains(source.filePath()),"源码证据不属于所选仓库提交");
        sources.remove(source.id());sources.put(source.id(),source);
        require(sources.values().stream().mapToInt(s->s.text().length()).sum()<=Math.max(480000L,(long)inputBudget*12),"源码证据达到检查点存储预算，请缩小取证范围");
    }
    static void validateFindings(Collection<Finding> findings,Set<String> refs,Set<String> ids) {
        require(findings.size()<=60,"规则数量超限");
        for(var f:findings) {
            require(f.title()!=null && !f.title().isBlank() && f.description()!=null && f.description().length()<=2000 && f.condition()!=null && !f.condition().isBlank() && f.condition().length()<=2000,"规则需要名称、描述和适用条件");
            require(f.operationRefs()!=null && refs.containsAll(f.operationRefs()),"规则引用了范围外 API");
            require(f.evidenceIds()!=null && !f.evidenceIds().isEmpty() && ids.containsAll(f.evidenceIds()),"规则必须引用真实读取的源码");
        }
    }
    static void validateChecks(Collection<Check> checks,Set<String> ids) {
        require(checks.size()<=AREAS.size(),"取证检查项过多");var seen=new HashSet<String>();
        for(var c:checks) {
            require(AREAS.contains(c.area()) && seen.add(c.area()) && Set.of("VERIFIED","NOT_APPLICABLE","UNKNOWN").contains(Objects.toString(c.state(),"")),"取证检查项或状态无效");
            require(c.explanation()!=null && !c.explanation().isBlank() && c.explanation().length()<=2000 && c.evidenceIds()!=null && ids.containsAll(c.evidenceIds()),"取证检查项缺少说明或引用了未知证据");
            require("UNKNOWN".equals(c.state()) || !c.evidenceIds().isEmpty(),"已证实或不适用的结论都需要源码依据");
            require(c.gapKind()==null || Set.of("NONE","SOURCE_CONTINUATION","PRE_EXECUTION","BUSINESS_DECISION","EXTERNAL_UNAVAILABLE","TOOL_UNSUPPORTED","BUDGET_EXHAUSTED").contains(c.gapKind()),"取证缺口分类无效");
        }
    }
    static ArrayList<String> coverageGaps(Map<String,Check> checks,Map<String,RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads) {
        var gaps=new ArrayList<String>();
        if(sources.isEmpty())gaps.add("尚未读取源码证据");
        if(reads.stream().noneMatch(ApiDocumentationExploration::successfulDiscovery))gaps.add("尚未探索目录或内容");
        for(String area:AREAS)if(!checks.containsKey(area) || "UNKNOWN".equals(checks.get(area).state()))gaps.add(area+"："+(checks.containsKey(area)?checks.get(area).explanation():"尚未核对"));
        return gaps;
    }
    private static Report pausedIfBudget(Report report,int sliceEnd) {
        int cost=report.reads().stream().mapToInt(RepositoryExplorationTools::cost).sum();
        return sliceEnd>0 && cost>=sliceEnd && cost<TOTAL_READS
                ? new Report("PAUSED",report.summary(),report.scope(),report.findings(),report.questions(),report.sources(),report.reads(),report.checks()) : report;
    }
    private static boolean successfulDiscovery(ApiTestPlanningService.ReadEvent event) {
        if(event.result()==null)return false;
        var value=GSON.toJsonTree(event.result());
        if(!value.isJsonObject())return false;
        var result=value.getAsJsonObject();
        if(Set.of("LIST_TREE","SEARCH_TEXT").contains(event.action()))return !result.has("issue") && !result.has("status");
        if(!"BATCH".equals(event.action()) || !result.has("results"))return false;
        for(var item:result.getAsJsonArray("results")) {
            var row=item.getAsJsonObject();
            String action=row.getAsJsonObject("call").get("action").getAsString();
            var feedback=row.getAsJsonObject("result");
            if(Set.of("LIST_TREE","SEARCH_TEXT").contains(action) && !feedback.has("issue") && !feedback.has("status"))return true;
        }
        return false;
    }
    private static Report report(String state,String summary,RepositoryPlanningContext.Scope scope,List<Finding> findings,List<String> questions,Map<String,RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads,Map<String,Check> checks) {
        return new Report(state,summary,scope,List.copyOf(findings),questions.stream().distinct().toList(),List.copyOf(sources.values()),List.copyOf(reads),List.copyOf(checks.values()));
    }
    private static Report partial(RepositoryPlanningContext.Scope scope,List<Finding> findings,Map<String,RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads,Map<String,Check> checks,String reason) {
        var gaps=coverageGaps(checks,sources,reads);gaps.add(reason);
        return report("PARTIAL","已保留事实、读取记录和未完成的取证要求",scope,findings,gaps,sources,reads,checks);
    }
}
