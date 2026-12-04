package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.infra.common.SourceExploration.Options;
import org.springframework.stereotype.Service;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Supplements literal API contracts with evidenced, conditional repository context. */
@Service
public class ApiDocumentationExploration {
    public record Finding(String title,String description,String condition,List<String> operationRefs,List<String> evidenceIds) {}
    public record Decision(String action,Options exploration,String reply,List<Finding> findings,List<String> questions) {}
    public record Report(String state,String summary,RepositoryPlanningContext.Scope scope,List<Finding> findings,List<String> questions,
                         List<RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads) {}
    private final RepositoryCatalogClient catalog;private final FlowModelClient model;
    public ApiDocumentationExploration(RepositoryCatalogClient catalog,FlowModelClient model){this.catalog=catalog;this.model=model;}
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel) {
        return investigate(scope,operations,goal,selectedModel,r->{});
    }
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel,java.util.function.Consumer<Report> progress) {
        return investigate(scope,operations,goal,selectedModel,progress,null);
    }
    public Report investigate(RepositoryPlanningContext.Scope scope,List<TestingModel.Operation> operations,String goal,String selectedModel,java.util.function.Consumer<Report> progress,Report checkpoint) {
        if(scope==null)return new Report("NOT_ANALYZED","未选择统一仓库版本",null,List.of(),List.of("跨模块探索需要明确仓库、分支与提交"),List.of(),List.of());
        var sources=new LinkedHashMap<String,RepositoryCatalogClient.SourceEvidence>();var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();
        try {
            var inventory=catalog.inventory(scope.repositoryKey(),scope.branch(),scope.commitId(),null);
            require(inventory!=null && scope.repositoryKey().equals(inventory.repositoryKey()) && scope.branch().equals(inventory.branch()) && scope.commitId().equals(inventory.commitId()),"源码目录版本不匹配");
            var projects=inventory.modules().stream().map(RepositoryCatalogClient.Module::projectId).collect(java.util.stream.Collectors.toSet());
            require(operations.stream().flatMap(o->o.implementations().stream()).allMatch(i->projects.contains(i.projectId()) && scope.branch().equals(i.branch()) && scope.commitId().equals(i.commitId())),"目标 API 与探索仓库版本不一致");
            var refs=operations.stream().map(TestingModel.Operation::ref).collect(java.util.stream.Collectors.toSet());
            if(checkpoint!=null) {
                require(canonical(scope).equals(canonical(checkpoint.scope())),"探索检查点版本不一致");
                require(checkpoint.reads()!=null && checkpoint.reads().size()<=24 && checkpoint.sources()!=null,"探索检查点格式无效");
                for(var source:checkpoint.sources()) {
                    require(projects.contains(source.projectId()) && scope.commitId().equals(source.commitId()) && inventory.files().contains(source.filePath()),"检查点源码不属于所选仓库提交");sources.put(source.id(),source);
                }
                reads.addAll(checkpoint.reads());
            }
            var context=new LinkedHashMap<String,Object>();context.put("goal",Objects.toString(goal,"生成 API 文档"));context.put("repository",scope);
            context.put("repositoryOverview",RepositoryExplorationTools.overview(inventory));
            context.put("operations",operations.stream().map(o->Map.of("ref",o.ref(),"method",o.method(),"path",o.path(),"implementations",o.implementations())).toList());
            if(!reads.isEmpty())context.put("toolResult",reads.getLast().result());
            int corrections=0;var deadline=ModelDeadline.after(java.time.Duration.ofSeconds(900));
            for(int round=0;round<27;round++) {
                progress.accept(new Report("EXPLORING","正在浏览目录、搜索内容并读取相关源码",scope,List.of(),List.of(),List.copyOf(sources.values()),List.copyOf(reads)));
                int remaining=Math.max(0,24-reads.size());
                context.put("remainingExploration",remaining);context.put("sources",List.copyOf(sources.values()));context.put("allowedEvidenceIds",sources.keySet());
                context.put("reads",reads.stream().map(r->Map.of("action",r.action(),"targets",r.targets(),"sourceCount",r.sourceCount())).toList());
                ApiTestPlanningService.fitContext(context);
                var response=model.apiDocumentationPlan(selectedModel,context,deadline.next(java.time.Duration.ofSeconds(240)));
                try {
                    require(response!=null && !response.outputTruncated() && response.content()!=null && response.content().length()<=80000,"API 文档探索输出不完整");
                    Decision decision;
                    try {decision=read(response.content().strip().replaceFirst("^```(?:json)?\\s*","").replaceFirst("\\s*```$",""),Decision.class);}
                    catch(com.google.gson.JsonParseException e){throw new IllegalArgumentException("JSON 结构不符合约定："+e.getMessage());}
                    require(decision!=null && decision.action()!=null,"缺少探索动作");
                    if(decision.action().equals("DONE")) {
                        require(!sources.isEmpty() && reads.stream().anyMatch(r->Set.of("LIST_TREE","SEARCH_TEXT").contains(r.action())),"先探索目录或内容，并读取源码再交付");
                        require(decision.reply()!=null && decision.reply().length()<=4000 && decision.findings()!=null && decision.findings().size()<=30 && decision.questions()!=null && decision.questions().size()<=30,"探索摘要格式不完整或超限");
                        for(var f:decision.findings()) {
                            require(f.title()!=null && !f.title().isBlank() && f.description()!=null && f.description().length()<=2000 && f.condition()!=null && !f.condition().isBlank() && f.condition().length()<=2000,"规则需要名称、描述和适用条件");
                            require(f.operationRefs()!=null && refs.containsAll(f.operationRefs()),"规则引用了范围外 API");
                            require(f.evidenceIds()!=null && !f.evidenceIds().isEmpty() && sources.keySet().containsAll(f.evidenceIds()),"规则必须引用本次真实读取的源码");
                        }
                        return new Report(decision.questions().isEmpty()?"COMPLETE":"PARTIAL",decision.reply(),scope,decision.findings(),decision.questions(),List.copyOf(sources.values()),List.copyOf(reads));
                    }
                    require(remaining>0 && sources.values().stream().mapToInt(s->s.text().length()).sum()<160000,"探索预算已用完，请 DONE 并列出具体未分析范围");
                    require(RepositoryExplorationTools.ACTIONS.contains(decision.action()),"只支持 LIST_TREE、SEARCH_TEXT、READ_FILE 或 DONE");
                    var output=RepositoryExplorationTools.execute(catalog,scope,decision.action(),decision.exploration());
                    for(var s:output.sources()) {
                        require(projects.contains(s.projectId()) && scope.commitId().equals(s.commitId()) && inventory.files().contains(s.filePath()),"源码证据不属于所选仓库提交");sources.put(s.id(),s);
                    }
                    reads.add(new ApiTestPlanningService.ReadEvent(decision.action(),List.of(Objects.toString(decision.exploration().path(),"")),output.sources().size(),decision.exploration(),output.feedback()));
                    context.put("toolResult",output.feedback());context.remove("correction");
                } catch(IllegalArgumentException e) {if(++corrections>2)throw e;context.put("correction",e.getMessage());}
            }
            return incomplete(scope,sources,reads,"探索达到轮次预算，尚未生成完整结论");
        } catch(RuntimeException e) {
            if(Thread.currentThread().isInterrupted())throw e;
            return incomplete(scope,sources,reads,"跨模块探索未完成："+Objects.toString(e.getMessage(),e.getClass().getSimpleName()));
        }
    }
    private Report incomplete(RepositoryPlanningContext.Scope scope,Map<String,RepositoryCatalogClient.SourceEvidence> sources,List<ApiTestPlanningService.ReadEvent> reads,String reason) {
        return new Report("PARTIAL","已保留读取记录；尚无完整跨模块结论",scope,List.of(),List.of(reason),List.copyOf(sources.values()),List.copyOf(reads));
    }
}
