package io.yuan.octopus.scenario.testing;

import org.springframework.stereotype.Service;
import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Read-only, version-pinned investigation. Test designs do not require an executable flow. */
@Service
public class ApiTestPlanningService {
    public record Item(String id, String title, String category, List<String> preconditions,
                       List<String> steps, List<String> expected, List<String> evidenceIds,
                       String automation, List<String> missing) {}
    public record Decision(String action, List<String> operationRefs, List<String> files,
                           String reply, List<Item> testItems, List<String> questions) {}
    public record ReadEvent(String action, List<String> targets, int sourceCount) {}
    public record Result(String state, String reply, RepositoryPlanningContext.Scope scope,
                         List<Item> testItems, List<String> questions,
                         List<RepositoryCatalogClient.SourceEvidence> sources, List<ReadEvent> reads) {}
    private final RepositoryPlanningContext repositories;
    private final RepositoryCatalogClient catalog;
    private final FlowModelClient model;
    public ApiTestPlanningService(RepositoryPlanningContext repositories, RepositoryCatalogClient catalog, FlowModelClient model) {
        this.repositories=repositories; this.catalog=catalog; this.model=model;
    }
    public Result generate(RepositoryPlanningContext.Scope scope, String goal, String selectedModel,
                           List<PlanningDocuments.Document> documents) {
        return generate(scope,goal,selectedModel,documents,Map.of());
    }
    public Result generate(RepositoryPlanningContext.Scope scope, String goal, String selectedModel,
                           List<PlanningDocuments.Document> documents,Map<String,Object> taskContext) {
        return generate(scope,goal,selectedModel,documents,taskContext,null,r->{});
    }
    public Result generate(RepositoryPlanningContext.Scope scope, String goal, String selectedModel,
                           List<PlanningDocuments.Document> documents,Map<String,Object> taskContext,
                           Result checkpoint,java.util.function.Consumer<Result> progress) {
        var resolved=repositories.resolve(scope,goal,Set.of());
        require(!resolved.operations().isEmpty(),"此版本没有可读取的 API，请先完成代码索引或调整模块范围");
        var inventory=catalog.inventory(scope.repositoryKey(),scope.branch(),scope.commitId(),null);
        require(scope.repositoryKey().equals(inventory.repositoryKey()) && scope.branch().equals(inventory.branch())
                && scope.commitId().equals(inventory.commitId()),"源码目录与所选版本不一致");
        var operations=new LinkedHashMap<String,TestingModel.Operation>();
        resolved.operations().forEach(o->operations.put(o.ref(),o));
        var sources=new LinkedHashMap<String,RepositoryCatalogClient.SourceEvidence>();
        var contracts=new LinkedHashMap<String,RepositoryCatalogClient.Contract>();
        var reads=new ArrayList<ReadEvent>();
        var readFiles=new HashSet<String>();
        var allowedProjects=inventory.modules().stream().map(RepositoryCatalogClient.Module::projectId).collect(java.util.stream.Collectors.toSet());
        if(checkpoint!=null) {
            require(canonical(scope).equals(canonical(checkpoint.scope())),"取证检查点与本轮版本不一致");
            addSources(checkpoint.sources(),scope,allowedProjects,sources);reads.addAll(checkpoint.reads());
            reads.stream().filter(r->r.action().equals("READ_FILES")).forEach(r->readFiles.addAll(r.targets()));
        }
        var context=new LinkedHashMap<String,Object>();
        context.put("goal",goal);context.put("repository",scope);context.put("documents",documents);
        context.put("taskContext",taskContext);
        context.put("operations",resolved.operations().stream().map(o->Map.of("ref",o.ref(),"method",o.method(),"path",o.path())).toList());
        context.put("files",inventory.files().stream().filter(f->scope.modulePaths()==null || scope.modulePaths().isEmpty()
                || scope.modulePaths().stream().anyMatch(p->f.startsWith(p+"/"))).limit(120).toList());
        context.put("fileCount",inventory.files().size());
        context.put("fileDiscovery","files 只列出部分路径；可通过 SEARCH_FILES 按类名、文件名或目录查找其余文件");
        context.put("contracts",contracts);context.put("reads",reads);
        // An explicitly named route is always investigated, before asking any model to plan tests.
        for(var operation:resolved.operations()) if((mentionsRoute(goal,operation.path()) || reads.stream().anyMatch(r->r.action().equals("READ_API") && r.targets().contains(operation.method()+" "+operation.path()))) && contracts.size()<6)
            readApi(operation,scope,allowedProjects,contracts,sources,reads);
        int repairs=0,searches=(int)reads.stream().filter(r->r.action().equals("SEARCH_FILES")).count();
        var deadline=ModelDeadline.after(java.time.Duration.ofSeconds(900));
        for(int round=0;round<14;round++) {
            progress.accept(new Result("ANALYZING","正在根据 API 实现设计测试项",scope,List.of(),List.of(),List.copyOf(sources.values()),List.copyOf(reads)));
            context.put("sources",List.copyOf(sources.values()));
            context.put("allowedEvidenceIds",List.copyOf(sources.keySet()));
            long remainingReads=sources.values().stream().mapToInt(s->s.text().length()).sum()>=120000?0:
                    Math.max(0,6-reads.stream().filter(r->!r.action().equals("SEARCH_FILES")).count());
            context.put("remainingReads",remainingReads);
            context.put("remainingSearches",4-searches);
            fitContext(context);
            var response=model.apiTestPlan(selectedModel,context,deadline.next(java.time.Duration.ofSeconds(240)));
            try {
                require(!response.outputTruncated() && response.content()!=null && response.content().length()<=100000,"测试规划输出不完整");
                Decision decision;
                try {decision=read(response.content().strip().replaceFirst("^```(?:json)?\\s*","").replaceFirst("\\s*```$",""),Decision.class);}
                catch(com.google.gson.JsonParseException malformed) {throw new IllegalArgumentException("请返回完整的单个 JSON 对象");}
                require(decision!=null && decision.action()!=null,"测试规划缺少动作");
                if("DONE".equals(decision.action())) {
                    require(!readFiles.isEmpty(),"必须继续读取入口所委托的实现文件，再决定测试项；不能只凭接口契约结束");
                    validate(decision,sources.keySet(),!contracts.isEmpty());
                    return new Result(decision.testItems().isEmpty()?"NEEDS_INPUT":"DRAFT",decision.reply(),scope,
                            decision.testItems(),decision.questions(),List.copyOf(sources.values()),List.copyOf(reads));
                }
                require(remainingReads>0,"源码读取预算已用完，请基于现有证据交付并说明缺口");
                if("READ_API".equals(decision.action())) {
                    require(decision.operationRefs()!=null && !decision.operationRefs().isEmpty() && decision.operationRefs().size()<=3,"每次选择一至三个真实 API");
                    require(operations.keySet().containsAll(decision.operationRefs()),"API 不属于所选版本候选");
                    require(decision.operationRefs().stream().anyMatch(ref->!contracts.containsKey(ref)),"这些 API 已读取，请继续检查实现或交付");
                    for(String ref:decision.operationRefs()) if(!contracts.containsKey(ref))
                        readApi(operations.get(ref),scope,allowedProjects,contracts,sources,reads);
                } else if("SEARCH_FILES".equals(decision.action())) {
                    require(searches<4 && decision.files()!=null && !decision.files().isEmpty() && decision.files().size()<=6
                            && decision.files().stream().allMatch(q->q!=null && !q.isBlank() && q.length()<=160),"按一至六个文件名或路径关键词检索");
                    var matches=new LinkedHashMap<String,Object>();
                    for(String query:decision.files()) {
                        var found=inventory.files().stream().filter(f->f.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))).toList();
                        matches.put(query,Map.of("total",found.size(),"files",found.stream().limit(40).toList()));
                    }
                    context.put("fileSearchResults",matches);searches++;
                    reads.add(new ReadEvent("SEARCH_FILES",decision.files(),0));
                } else if("READ_FILES".equals(decision.action())) {
                    require(decision.files()!=null && !decision.files().isEmpty() && decision.files().size()<=30,"请选择要读取的文件");
                    var resolvedFiles=new LinkedHashSet<String>();var unresolved=new ArrayList<String>();
                    for(String requested:decision.files()) {
                        String file=resolveFile(requested,inventory.files());
                        if(file==null)unresolved.add(requested);else if(!readFiles.contains(file))resolvedFiles.add(file);
                    }
                    context.put("fileReadFeedback",Map.of("notFoundOrAmbiguous",unresolved,"alreadyRead",List.copyOf(readFiles),"remainingFiles",resolvedFiles.stream().skip(6).toList(),
                            "instruction","notFoundOrAmbiguous 不在当前版本目录或存在歧义，请检索真实路径；不得将缺失文件当已读取。已读文件无需重复。"));
                    var files=resolvedFiles.stream().limit(6).toList();
                    if(files.isEmpty()) {context.put("correction","本轮没有新文件可读，使用检索结果中的真实路径，或依据已有证据交付并注明缺口");continue;}
                    var evidence=catalog.readFiles(new RepositoryAnalysisService.Request(scope.repositoryKey(),scope.branch(),scope.commitId(),null,null),files);
                    require(evidence.stream().allMatch(s->files.contains(s.filePath())),"源码文件与读取请求不一致");
                    addSources(evidence,scope,allowedProjects,sources);readFiles.addAll(files);
                    reads.add(new ReadEvent("READ_FILES",files,evidence.size()));
                } else throw new IllegalArgumentException("动作只能为 READ_API、SEARCH_FILES、READ_FILES 或 DONE");
                context.remove("correction");
            } catch(IllegalArgumentException invalid) {
                if(++repairs>2)throw invalid;
                context.put("correction",Objects.toString(invalid.getMessage(),"请按约定结构重新生成"));
            }
        }
        throw new FlowFailure(FlowFailure.Code.MODEL_RESPONSE_INVALID,null,"测试规划未能在取证预算内完成，请重试；未执行业务请求");
    }
    /** Keep complete evidence in the artifact, but bound the model packet including catalog and history. */
    static void fitContext(Map<String,Object> context) {
        int size=canonical(context).length();
        if(size<=200000)return;
        var evidence=(List<RepositoryCatalogClient.SourceEvidence>)context.get("sources");
        if(evidence!=null && !evidence.isEmpty()) {
            int sourceSize=canonical(evidence).length();
            int perSource=Math.max(300,Math.min(10000,(180000-(size-sourceSize))/evidence.size()));
            context.put("sources",evidence.stream().map(s->new RepositoryCatalogClient.SourceEvidence(s.id(),s.projectId(),s.commitId(),s.filePath(),s.lineStart(),s.lineEnd(),s.kind(),
                    s.text().substring(0,Math.min(perSource,s.text().length())),s.truncated() || s.text().length()>perSource)).toList());
            context.put("contextWarning","部分源码片段因上下文预算截断；仅能据已提供部分设计测试，覆盖缺口必须保留");
        }
        require(canonical(context).length()<=220000,"测试规划上下文超过预算，请缩小 API 范围或参考文件");
    }
    static boolean mentionsRoute(String goal,String path) {
        return java.util.regex.Pattern.compile("(?<![A-Za-z0-9_/{-])"+java.util.regex.Pattern.quote(path)+"(?![A-Za-z0-9_/}-])").matcher(goal).find();
    }
    private void readApi(TestingModel.Operation operation,RepositoryPlanningContext.Scope scope,Set<Long> projects,
                         Map<String,RepositoryCatalogClient.Contract> contracts,Map<String,RepositoryCatalogClient.SourceEvidence> sources,List<ReadEvent> reads) {
        var impl=operation.implementations().getFirst();
        var packet=catalog.sourceContext(impl,operation.method(),operation.path());var c=packet.contract();
        require(c.projectId()==impl.projectId() && scope.commitId().equals(c.commitId()) && scope.branch().equals(c.branch())
                && impl.signature().replaceAll("\\s+","").equals(c.signature().replaceAll("\\s+",""))
                && operation.path().equals(c.path()) && operation.method().equals(c.httpMethod()),"API 源码契约与所选版本不一致");
        addSources(packet.sources(),scope,projects,sources);contracts.put(operation.ref(),c);
        var target=List.of(operation.method()+" "+operation.path());
        if(reads.stream().noneMatch(r->r.action().equals("READ_API") && r.targets().equals(target)))
            reads.add(new ReadEvent("READ_API",target,packet.sources().size()));
    }
    static String resolveFile(String requested,List<String> inventory) {
        if(requested==null || requested.contains(".."))return null;
        if(inventory.contains(requested))return requested;
        var matches=inventory.stream().filter(f->requested.endsWith("/"+f) || !requested.contains("/") && f.endsWith("/"+requested)).toList();
        return matches.size()==1?matches.getFirst():null;
    }
    private static void addSources(List<RepositoryCatalogClient.SourceEvidence> evidence,RepositoryPlanningContext.Scope scope,
                                   Set<Long> projects,Map<String,RepositoryCatalogClient.SourceEvidence> sources) {
        for(var s:evidence) {
            require(scope.commitId().equals(s.commitId()) && projects.contains(s.projectId()),"源码证据不属于所选仓库版本");
            if(!"UNSUPPORTED".equals(s.kind()))sources.putIfAbsent(s.id(),s);
        }
        require(sources.values().stream().mapToInt(s->s.text().length()).sum()<=240000,"源码取证已达到大小限制");
    }
    static void validate(Decision d,Set<String> evidence,boolean hasContract) {
        require(hasContract && d.reply()!=null && !d.reply().isBlank() && d.reply().length()<=6000,"必须先读取 API 契约并给出结论");
        require(d.testItems()!=null && d.testItems().size()<=30 && d.questions()!=null && d.questions().size()<=30,"测试项或缺口数量无效");
        require(!d.testItems().isEmpty() || !d.questions().isEmpty(),"没有测试项时必须说明具体缺口");
        var ids=new HashSet<String>();
        for(var item:d.testItems()) {
            require(item!=null && item.id()!=null && ids.add(item.id()) && item.title()!=null && !item.title().isBlank(),"测试项标识或标题无效");
            require(Set.of("NORMAL","ERROR","BOUNDARY","STATE","SECURITY").contains(Objects.toString(item.category(),"")),"测试分类无效");
            require(item.preconditions()!=null && item.steps()!=null && !item.steps().isEmpty() && item.expected()!=null && !item.expected().isEmpty()
                    && item.missing()!=null,"测试项需要前置条件、步骤、预期和缺口");
            require(item.evidenceIds()!=null && !item.evidenceIds().isEmpty() && evidence.containsAll(item.evidenceIds()),"测试项必须引用本轮已读取的源码证据");
            require(Set.of("API","INTEGRATION","UNIT","MANUAL").contains(Objects.toString(item.automation(),"")),"测试执行层级无效");
        }
    }
}
