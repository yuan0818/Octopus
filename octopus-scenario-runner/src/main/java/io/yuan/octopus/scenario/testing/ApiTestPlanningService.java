package io.yuan.octopus.scenario.testing;

import org.springframework.stereotype.Service;
import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Read-only, version-pinned investigation. Test designs do not require an executable flow. */
@Service
public class ApiTestPlanningService {
    private static final int API_READ_LIMIT=12, FILE_READ_LIMIT=6, METHOD_READ_LIMIT=6, SEARCH_LIMIT=4, EXPLORATION_LIMIT=24, REPAIR_LIMIT=2;
    public record Item(String id, String title, String category, List<String> preconditions,
                       List<String> steps, List<String> expected, List<String> evidenceIds,
                       String automation, List<String> missing,CaseDesign execution,List<Gap> gaps) {
        public Item(String id,String title,String category,List<String> preconditions,List<String> steps,List<String> expected,List<String> evidenceIds,String automation,List<String> missing,CaseDesign execution){this(id,title,category,preconditions,steps,expected,evidenceIds,automation,missing,execution,null);}
        public List<String> blockingGaps(){return gaps==null?missing:gaps.stream().filter(g->!Set.of("PRE_EXECUTION","OPTIONAL").contains(g.kind())).map(Gap::description).toList();}
        public List<String> runtimeConditions(){var conditions=new ArrayList<>(preconditions);if(gaps!=null)gaps.stream().filter(g->"PRE_EXECUTION".equals(g.kind())).map(Gap::description).forEach(conditions::add);return conditions.stream().distinct().toList();}

        public Item(String id,String title,String category,List<String> preconditions,List<String> steps,List<String> expected,List<String> evidenceIds,String automation,List<String> missing) {
            this(id,title,category,preconditions,steps,expected,evidenceIds,automation,missing,null);
        }
    }
    public record Gap(String kind,String description) {}
    public record FunctionCall(String name,String argumentsJson) {}
    public record Decision(String action, List<String> operationRefs, List<String> files,
                           String reply, List<Item> testItems, List<String> questions,
                           io.yuan.octopus.infra.common.SourceExploration.Options exploration,List<io.yuan.octopus.infra.common.SourceExploration.Call> calls,List<DatastoreSchemaService.Request> schemaRequests,List<FunctionCall> functionCalls,List<StorageVerification.Review> storageReviews) {
        public Decision(String action,List<String> operationRefs,List<String> files,String reply,List<Item> testItems,List<String> questions,io.yuan.octopus.infra.common.SourceExploration.Options exploration,List<io.yuan.octopus.infra.common.SourceExploration.Call> calls,List<DatastoreSchemaService.Request> schemaRequests,List<FunctionCall> functionCalls) {this(action,operationRefs,files,reply,testItems,questions,exploration,calls,schemaRequests,functionCalls,List.of());}
        public Decision(String action,List<String> operationRefs,List<String> files,String reply,List<Item> testItems,List<String> questions,io.yuan.octopus.infra.common.SourceExploration.Options exploration,List<io.yuan.octopus.infra.common.SourceExploration.Call> calls,List<DatastoreSchemaService.Request> schemaRequests) {this(action,operationRefs,files,reply,testItems,questions,exploration,calls,schemaRequests,List.of());}
        public Decision(String action,List<String> operationRefs,List<String> files,String reply,List<Item> testItems,List<String> questions,io.yuan.octopus.infra.common.SourceExploration.Options exploration,List<io.yuan.octopus.infra.common.SourceExploration.Call> calls) {this(action,operationRefs,files,reply,testItems,questions,exploration,calls,List.of());}
        public Decision(String action,List<String> operationRefs,List<String> files,String reply,List<Item> testItems,List<String> questions,io.yuan.octopus.infra.common.SourceExploration.Options exploration) {this(action,operationRefs,files,reply,testItems,questions,exploration,List.of());}
        public Decision(String action,List<String> operationRefs,List<String> files,String reply,List<Item> testItems,List<String> questions) {this(action,operationRefs,files,reply,testItems,questions,null);}
    }
    public record ReadEvent(String action, List<String> targets, int sourceCount,
                            io.yuan.octopus.infra.common.SourceExploration.Options options,Object result) {
        public ReadEvent(String action,List<String> targets,int sourceCount){this(action,targets,sourceCount,null,null);}
    }
    public record Result(String state, String reply, RepositoryPlanningContext.Scope scope,
                         List<Item> testItems, List<String> questions,
                         List<RepositoryCatalogClient.SourceEvidence> sources, List<ReadEvent> reads,List<ExplorationAgenda.Gap> pendingExploration) {
        public Result(String state,String reply,RepositoryPlanningContext.Scope scope,List<Item> testItems,List<String> questions,List<RepositoryCatalogClient.SourceEvidence> sources,List<ReadEvent> reads){this(state,reply,scope,testItems,questions,sources,reads,ExplorationAgenda.pending(reads));}
    }
    @org.springframework.beans.factory.annotation.Autowired(required=false) private RequirementStore requirements;
    private final RepositoryPlanningContext repositories;
    private final RepositoryCatalogClient catalog;
    private final FlowModelClient model;
    @org.springframework.beans.factory.annotation.Autowired private DatastoreSchemaService datastoreSchemas;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private io.yuan.octopus.scenario.extension.FunctionCatalogService functionCatalog;
    @org.springframework.beans.factory.annotation.Value("${scenario.testing.investigation-context-tokens:0}") private int contextTokens;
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
        int inputBudget=investigationBudget(model.inputTokenBudget(selectedModel),contextTokens);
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
            addSources(checkpoint.sources(),scope,allowedProjects,sources,inputBudget);reads.addAll(checkpoint.reads());
            reads.stream().filter(r->r.action().equals("READ_FILES")).forEach(r->readFiles.addAll(r.targets()));
        }
        var requirementSnapshot=RequirementTrace.snapshot(reads);
        if(requirementSnapshot==null) {
            requirementSnapshot=requirements==null?Requirements.Snapshot.empty(scope):requirements.snapshot(scope,operations.keySet());
            reads.add(new ReadEvent("LOAD_REQUIREMENTS",requirementSnapshot.clauses().stream().map(Requirements.ClauseEvidence::ref).toList(),0,null,requirementSnapshot));
        }
        var modelTaskContext=new LinkedHashMap<String,Object>(taskContext);
        if(taskContext.get("apiDocumentationExploration") instanceof ApiDocumentationExploration.Report report && report.scope()!=null) {
            require(scope.repositoryKey().equals(report.scope().repositoryKey()) && scope.branch().equals(report.scope().branch()) && scope.commitId().equals(report.scope().commitId()),"文档探索证据与目标版本不一致");
            if(checkpoint==null) {
                addSources(report.sources(),scope,allowedProjects,sources,inputBudget);
                if(!report.sources().isEmpty())reads.add(new ReadEvent("REUSE_DOCUMENTATION",report.sources().stream().map(RepositoryCatalogClient.SourceEvidence::filePath).distinct().toList(),report.sources().size()));
            }
            modelTaskContext.put("apiDocumentationExploration",Map.of("state",report.state(),"summary",report.summary(),"findings",report.findings(),"questions",report.questions(),"checks",report.checks()==null?List.of():report.checks()));
        }
        var datastore=DatastoreDesign.context(scope,taskContext);
        String environment=Objects.toString(taskContext.get("environment"),"");
        var priorFunctionResults=reads.stream().filter(r->"FUNCTION_TOOL".equals(r.action())).map(ReadEvent::result).toList();
        int priorFunctionCalls=priorFunctionResults.size();
        var functionLoop=functionCatalog==null?null:new io.yuan.octopus.scenario.extension.FunctionToolLoop(functionCatalog,prepared->{
            var check=(Map<?,?>)prepared.get("check");
            var assertion=new TestingModel.Assertion("prepared",(String)check.get("kind"),null,CaseDesign.value((String)check.get("expectedJson")));
            for(var read:DatastoreChecks.reads(assertion)) {
                require(Objects.equals(datastore.connections().get(read.connection()),read.kind()),"只能配置本轮所选环境中的数据连接");
                DatastoreSchemaService.validate(read,DatastoreSchemaService.snapshots(reads,environment));
            }
        });
        boolean completeQueryCoverage=!datastore.connections().isEmpty() && DatastoreDesign.completeResponseRequested(goal);
        var context=new LinkedHashMap<String,Object>();
        context.put("contextTokenBudget",inputBudget);context.put("goal",goal);context.put("repository",scope);context.put("documents",documents);
        context.put("taskContext",modelTaskContext);
        context.put("requirements",requirementSnapshot);context.put("requirementPolicy",Requirements.POLICY);
        if(checkpoint!=null && checkpoint.testItems()!=null && !checkpoint.testItems().isEmpty())
            context.put("previousDesign",Map.of("testItems",checkpoint.testItems(),"questions",checkpoint.questions(),"instruction","上一稿仅供复核，行为结论须重新对照当前源码证据，已查明的事实不能继续列为待确认"));
        context.put("operations",resolved.operations().stream().map(o->Map.of("ref",o.ref(),"method",o.method(),"path",o.path())).toList());
        context.put("repositoryOverview",RepositoryExplorationTools.overview(inventory));
        context.put("contracts",contracts);
        context.put("datastoreCoverageRequired",completeQueryCoverage);
        if(functionLoop!=null) {
            context.put("functionTools",io.yuan.octopus.scenario.extension.FunctionCatalog.metaTools());
            context.put("functionResults",priorFunctionResults);
        }
        if(!reads.isEmpty() && reads.getLast().result()!=null)context.put("toolResult",reads.getLast().result());
        // An explicitly named route is always investigated, before asking any model to plan tests.
        for(var operation:resolved.operations()) if((mentionsRoute(goal,operation.path()) || reads.stream().anyMatch(r->r.action().equals("READ_API") && r.targets().contains(operation.method()+" "+operation.path()))) && contracts.size()<API_READ_LIMIT)
            readApi(operation,scope,allowedProjects,contracts,sources,reads,inputBudget);
        int explorationStart=(int)reads.stream().filter(r->RepositoryExplorationTools.ACTIONS.contains(r.action())).mapToInt(RepositoryExplorationTools::cost).sum();
        int explorationEnd=Math.min(96,explorationStart+EXPLORATION_LIMIT);
        if(!reads.isEmpty() && "READ_API_ERROR".equals(reads.getLast().action()))context.put("toolResult",reads.getLast().result());
        context.put("contractGaps",reads.stream().filter(r->"READ_API_ERROR".equals(r.action())).map(ReadEvent::result).toList());
        int initialReadCount=reads.size();
        var stage=new ModelStage("API_TEST_DESIGN",reads);
        var items=new LinkedHashMap<String,Item>();
        if(checkpoint!=null && checkpoint.testItems()!=null)checkpoint.testItems().forEach(i->items.put(i.id(),i));
        int searches=(int)reads.stream().filter(r->r.action().equals("SEARCH_FILES")).count();
        var deadline=ModelDeadline.after(java.time.Duration.ofSeconds(900));
        for(int round=0;round<API_READ_LIMIT+FILE_READ_LIMIT+METHOD_READ_LIMIT+SEARCH_LIMIT+EXPLORATION_LIMIT+REPAIR_LIMIT+1;round++) {
            if(reads.size()>initialReadCount && RepositoryExplorationTools.stalled(reads))return new Result("NEEDS_INPUT","连续查询未带来新证据，已保留检查点",scope,List.copyOf(items.values()),List.of("需要调整检索范围或补查路径；源码结论尚未查明"),List.copyOf(sources.values()),List.copyOf(reads));
            progress.accept(new Result("ANALYZING","正在根据 API 实现设计测试项",scope,List.copyOf(items.values()),List.of(),List.copyOf(sources.values()),List.copyOf(reads)));
            context.put("sources",List.copyOf(sources.values()));
            context.put("reads",reads.stream().map(r->Map.of("action",r.action(),"targets",r.targets(),"sourceCount",r.sourceCount())).toList());
            int remainingExploration=Math.max(0,explorationEnd-(int)reads.stream().filter(r->RepositoryExplorationTools.ACTIONS.contains(r.action())).mapToInt(RepositoryExplorationTools::cost).sum());
            context.put("remainingExploration",remainingExploration);
            var evidenceIds=sources.values().stream().filter(s->!Set.of("SOURCE_INDEX","UNSUPPORTED").contains(s.kind())).map(RepositoryCatalogClient.SourceEvidence::id).collect(java.util.stream.Collectors.toSet());
            context.put("allowedEvidenceIds",evidenceIds);
            // Contracts and implementation batches have independent budgets. Older checkpoints may
            // have spent every file read without a contract: reserve access to the missing prerequisite.
            boolean withinSourceBudget=sources.values().stream().mapToLong(s->s.text().length()).sum()<Math.max(240000L,(long)inputBudget*12);
            int remainingApiReads=withinSourceBudget || contracts.isEmpty()?Math.max(0,API_READ_LIMIT-contracts.size()):0;
            long remainingFileReads=withinSourceBudget || readFiles.isEmpty()
                    ?Math.max(0,FILE_READ_LIMIT-reads.stream().filter(r->r.action().startsWith("READ_FILES")).count()):0;
            long remainingMethodReads=Math.max(0,METHOD_READ_LIMIT-reads.stream().filter(r->r.action().startsWith("READ_METHODS")).count());
            boolean hasImplementation=!readFiles.isEmpty() || reads.stream().anyMatch(r->Set.of("READ_METHODS","READ_FILE","BATCH","REUSE_DOCUMENTATION").contains(r.action()) && r.sourceCount()>0);
            context.put("remainingApiReads",remainingApiReads);
            context.put("remainingFileReads",remainingFileReads);
            context.put("remainingMethodReads",remainingMethodReads);
            context.put("remainingReads",remainingApiReads+remainingFileReads+remainingMethodReads+remainingExploration);
            context.put("remainingSearches",Math.max(0,SEARCH_LIMIT-searches));
            context.put("requiredAction","");
            var schemaSnapshots=DatastoreSchemaService.snapshots(reads,environment);
            context.put("datastoreSchemas",schemaSnapshots);
            var fieldInventory=contracts.keySet().stream().filter(ref->operations.containsKey(ref) && operations.get(ref).responseSchema()!=null)
                    .map(ref->Map.of("operationRef",ref,"responses",operations.get(ref).responseSchema().keySet().stream()
                            .filter(k->k.matches("[0-9]{3}")).collect(java.util.stream.Collectors.toMap(k->k,k->DatastoreResponseCoverage.fields(operations.get(ref),Integer.parseInt(k)))))).toList();
            context.put("responseFieldInventory",fieldInventory);
            context.put("storageReviews",StorageVerification.reviews(reads));
            context.put("storageReviewRequired",true);
            if(completeQueryCoverage)for(var inventoryEntry:fieldInventory) {
                var target=List.of((String)inventoryEntry.get("operationRef"));
                if(reads.stream().noneMatch(r->"READ_RESPONSE_FIELDS".equals(r.action()) && r.targets().equals(target)))
                    reads.add(new ReadEvent("READ_RESPONSE_FIELDS",target,0,null,inventoryEntry));
            }
            context.put("completionRequirements",Map.of("needsApiContract",contracts.isEmpty(),"needsImplementation",!hasImplementation));
            fitContext(context);
            context.put("savedDesignItems",List.copyOf(items.values()));
            context.put("pendingExploration",ExplorationAgenda.pending(reads));
            FlowModelClient.Response response;
            try {response=stage.call(()->model.apiTestPlan(selectedModel,context,deadline.next(java.time.Duration.ofSeconds(240))));}
            catch(RuntimeException error) {progress.accept(new Result("PAUSED",error.getMessage(),scope,List.copyOf(items.values()),List.of(),List.copyOf(sources.values()),List.copyOf(reads)));throw error;}
            String action="";
            try {
                Decision decision=stage.parse(response,Decision.class);
                require(decision!=null && decision.action()!=null,"测试规划缺少动作");action=decision.action();
                if(Set.of("DONE","SAVE_ITEMS").contains(action)) {
                    var merged=new LinkedHashMap<>(items);
                    if(decision.testItems()!=null)decision.testItems().forEach(i->merged.put(i.id(),i));
                    require(!"SAVE_ITEMS".equals(action) || decision.testItems()!=null && !decision.testItems().isEmpty() && decision.testItems().size()<=3,"每批保存 1–3 项完整设计");
                    decision=new Decision(action,decision.operationRefs(),decision.files(),decision.reply(),List.copyOf(merged.values()),decision.questions(),decision.exploration(),decision.calls());
                    require(!contracts.isEmpty(),"必须先通过 READ_API 读取目标 API 契约；直接读取 Controller 文件不能替代契约取证");
                    require(hasImplementation,"必须继续读取入口所委托的实现文件，再决定测试项；不能只凭接口契约结束");
                    validate(decision,evidenceIds,!contracts.isEmpty());
                    var assessed=new LinkedHashMap<String,Item>();
                    for(var proposed:decision.testItems()) {
                        var item=RequirementTrace.attach(StorageVerification.attach(proposed,StorageVerification.reviews(reads)),requirementSnapshot);
                        if(item.gaps()!=null) {
                            require(item.gaps().stream().allMatch(g->g!=null && Set.of("SOURCE_CONTINUATION","PRE_EXECUTION","BUSINESS_DECISION","EXTERNAL_UNAVAILABLE","TOOL_UNSUPPORTED","BUDGET_EXHAUSTED","OPTIONAL").contains(g.kind()) && g.description()!=null && !g.description().isBlank()),"缺口需要明确分类");
                        }
                        if(item.execution()!=null) {
                            var limits=DatastoreResponseCoverage.contractLimits(item,operations,completeQueryCoverage);
                            if(limits!=null) {
                                reads.removeIf(r->Set.of("CHECK_RESPONSE_COVERAGE","BLOCK_DATASTORE_DESIGN").contains(r.action()) && r.targets().equals(List.of(item.id())));
                                reads.add(new ReadEvent("CHECK_RESPONSE_COVERAGE",List.of(item.id()),0,null,limits));
                                reads.add(new ReadEvent("BLOCK_DATASTORE_DESIGN",List.of(item.id()),0,null,Map.of("state","UNVALIDATED_QUERY_PROPOSAL","design",item)));
                                assessed.put(item.id(),DatastoreResponseCoverage.blocked(item,limits));
                                continue;
                            }
                            CaseDesign.validate(item.execution(),operations.keySet(),evidenceIds);
                            var storageCoverage=StorageVerification.inspect(item.execution(),datastore);
                            reads.removeIf(r->"CHECK_STORAGE_COVERAGE".equals(r.action()) && r.targets().equals(List.of(item.id())));
                            reads.add(new ReadEvent("CHECK_STORAGE_COVERAGE",List.of(item.id()),0,null,storageCoverage));
                            StorageVerification.requireComplete(storageCoverage);
                            for(var call:item.execution().calls())for(var check:call.checks())if(DatastoreChecks.supports(check.kind()))
                                for(var read:DatastoreChecks.reads(new TestingModel.Assertion(check.id(),check.kind(),check.path(),CaseDesign.value(check.expectedJson())))) DatastoreSchemaService.validate(read,schemaSnapshots);
                            var coverage=DatastoreResponseCoverage.inspect(item,operations,completeQueryCoverage);
                            reads.removeIf(r->"CHECK_RESPONSE_COVERAGE".equals(r.action()) && r.targets().equals(List.of(item.id())));
                            if(!coverage.fields().isEmpty())reads.add(new ReadEvent("CHECK_RESPONSE_COVERAGE",List.of(item.id()),0,null,coverage));
                            if(DatastoreResponseCoverage.unsupported(coverage)) {
                                reads.removeIf(r->"BLOCK_DATASTORE_DESIGN".equals(r.action()) && r.targets().equals(List.of(item.id())));
                                reads.add(new ReadEvent("BLOCK_DATASTORE_DESIGN",List.of(item.id()),0,null,item));
                                assessed.put(item.id(),DatastoreResponseCoverage.blocked(item,coverage));
                                continue;
                            }
                            DatastoreResponseCoverage.validate(coverage);
                            DesignedCaseCompiler.materialize(item,operations,hash(scope),datastore);
                        }
                        else if(Boolean.TRUE.equals(taskContext.get("structuredCaseDesign")) && "API".equals(item.automation()))
                            require(!item.missing().isEmpty(),"API 设计 "+item.id()+" 缺少结构化 execution；请填写调用、绑定、响应分支与断言");
                        reads.removeIf(r->r.action().equals("CHECK_REQUIREMENT_COVERAGE") && r.targets().equals(List.of(item.id())));
                        reads.add(new ReadEvent("CHECK_REQUIREMENT_COVERAGE",List.of(item.id()),0,null,RequirementTrace.report(item.execution(),List.of())));
                        assessed.put(item.id(),item);
                    }
                    decision=new Decision(action,decision.operationRefs(),decision.files(),decision.reply(),List.copyOf(assessed.values()),decision.questions(),decision.exploration(),decision.calls());
                    items.clear();items.putAll(assessed);stage.accepted();
                    progress.accept(new Result("ANALYZING",decision.reply(),scope,List.copyOf(items.values()),decision.questions(),List.copyOf(sources.values()),List.copyOf(reads)));
                    if("SAVE_ITEMS".equals(action)){context.remove("correction");continue;}
                    return new Result(decision.testItems().isEmpty()?"NEEDS_INPUT":"DRAFT",decision.reply(),scope,
                            decision.testItems(),decision.questions(),List.copyOf(sources.values()),List.copyOf(reads));
                }
                if("ASSESS_STORAGE".equals(decision.action())) {
                    require(hasImplementation,"识别存储前必须读取入口委托的实现，不能只凭连接配置或接口契约");
                    StorageVerification.validateConnections(decision.storageReviews(),datastore);
                    StorageVerification.save(decision.storageReviews(),reads,contracts.keySet(),evidenceIds);
                    context.put("toolResult",Map.of("state","RECORDED","storageReviews",StorageVerification.reviews(reads)));
                } else if("FUNCTION_TOOLS".equals(decision.action())) {
                    require(functionLoop!=null && !functionLoop.exhausted(),"工具发现预算已用完或目录不可用");
                    require(decision.functionCalls()!=null && !decision.functionCalls().isEmpty() && decision.functionCalls().size()<=3,"每轮调用 1–3 个目录工具");
                    require(priorFunctionCalls+functionLoop.calls()+decision.functionCalls().size()<=io.yuan.octopus.scenario.extension.FunctionToolLoop.MAX_CALLS,"工具调用预算已用完，请保留具体缺口");
                    var toolCalls=new ArrayList<Map<String,Object>>();
                    for(var call:decision.functionCalls()) {
                        var arguments=CaseDesign.value(call.argumentsJson());require(arguments instanceof Map<?,?>,"工具参数必须是 JSON 对象");
                        toolCalls.add(Map.of("name",call.name(),"arguments",arguments));
                    }
                    int start=functionLoop.results().size();functionLoop.execute(toolCalls);
                    for(var result:functionLoop.results().subList(start,functionLoop.results().size()))
                        reads.add(new ReadEvent("FUNCTION_TOOL",List.of((String)result.get("name")),0,null,result));
                    var results=new ArrayList<Object>(priorFunctionResults);results.addAll(functionLoop.results());
                    context.put("functionResults",results);context.put("toolResult",functionLoop.results().getLast());
                } else if("READ_DATASTORE_SCHEMA".equals(decision.action())) {
                    require(datastoreSchemas!=null && decision.schemaRequests()!=null && !decision.schemaRequests().isEmpty() && decision.schemaRequests().size()<=3,"请选择 1–3 个已配置 SQL 连接及目标表");
                    require(reads.stream().filter(r->r.action().startsWith("READ_DATASTORE_SCHEMA")).count()+decision.schemaRequests().size()<=12,"DDL 读取预算已用完，请保留结构缺口");
                    for(var request:decision.schemaRequests()) {
                        var source=new io.yuan.octopus.verification.VerificationPlan.Source(scope.repositoryKey(),request.modulePath(),request.connectionId());
                        require("SQL".equals(datastore.connections().get(source)),"只能读取本轮已配置 SQL 连接的 DDL");
                        try {
                            var snapshot=datastoreSchemas.read(source,environment,request.tables());
                            reads.add(new ReadEvent("READ_DATASTORE_SCHEMA",List.of(request.connectionId()+":"+String.join(",",request.tables())),0,null,snapshot));
                            context.put("toolResult",snapshot);
                        } catch(IllegalArgumentException error) {toolFailure(context,reads,"READ_DATASTORE_SCHEMA",List.of(request.connectionId()),error);}
                    }
                } else if(RepositoryExplorationTools.ACTIONS.contains(decision.action())) {
                    require(remainingExploration>0,"源码探索预算已用完，请保留具体未读范围");
                    var output="BATCH".equals(decision.action())?RepositoryExplorationTools.batch(catalog,scope,decision.calls(),remainingExploration):ApiDocumentationExploration.repeated(reads,decision.action(),decision.exploration())
                            ?new RepositoryExplorationTools.Output(Map.of("status","NO_PROGRESS","message","相同查询已执行，请翻页、调整范围或按行补读"),List.of())
                            :RepositoryExplorationTools.attempt(catalog,scope,decision.action(),decision.exploration());
                    addSources(output.sources(),scope,allowedProjects,sources,inputBudget);
                    context.put("toolResult",output.feedback());
                    reads.add(new ReadEvent(decision.action(),"BATCH".equals(decision.action())?decision.calls().stream().map(c->c.action()+":"+Objects.toString(c.options().path(),"")).toList():List.of(Objects.toString(decision.exploration()==null?null:decision.exploration().path(),"")),output.sources().size(),decision.exploration(),output.feedback()));
                } else if("READ_API".equals(decision.action())) {
                    require(decision.operationRefs()!=null && !decision.operationRefs().isEmpty() && decision.operationRefs().size()<=3,"每次选择一至三个真实 API");
                    require(operations.keySet().containsAll(decision.operationRefs()),"API 不属于所选版本候选");
                    var unread=decision.operationRefs().stream().distinct().filter(ref->!contracts.containsKey(ref)).toList();
                    require(!unread.isEmpty(),"这些 API 已读取，请继续检查实现或交付");
                    require(unread.size()<=remainingApiReads,"API 契约读取预算不足，请减少选择数量或基于已有证据交付并说明缺口");
                    for(String ref:unread)
                        readApi(operations.get(ref),scope,allowedProjects,contracts,sources,reads,inputBudget);
                    if(!reads.isEmpty())context.put("toolResult",reads.getLast().result());
                } else if("SEARCH_FILES".equals(decision.action())) {
                    require(searches<SEARCH_LIMIT && decision.files()!=null && !decision.files().isEmpty() && decision.files().size()<=6
                            && decision.files().stream().allMatch(q->q!=null && !q.isBlank() && q.length()<=160),"按一至六个文件名或路径关键词检索");
                    var matches=new LinkedHashMap<String,Object>();
                    for(String query:decision.files()) {
                        var found=inventory.files().stream().filter(f->f.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))).toList();
                        matches.put(query,Map.of("total",found.size(),"files",found.stream().limit(40).toList()));
                    }
                    context.put("fileSearchResults",matches);searches++;
                    reads.add(new ReadEvent("SEARCH_FILES",decision.files(),0));
                } else if("READ_FILES".equals(decision.action())) {
                    require(remainingFileReads>0,"实现文件读取预算已用完，可继续读取尚缺的 API 契约，或基于现有证据交付并说明缺口");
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
                    try {
                        var evidence=catalog.readFiles(new RepositoryAnalysisService.Request(scope.repositoryKey(),scope.branch(),scope.commitId(),null,null),files);
                        require(evidence.stream().allMatch(s->files.contains(s.filePath())),"源码文件与读取请求不一致");
                        addSources(evidence,scope,allowedProjects,sources,inputBudget);
                        evidence.stream().filter(s->!Set.of("UNSUPPORTED","SOURCE_INDEX").contains(s.kind()) && !s.text().isBlank()).forEach(s->readFiles.add(s.filePath()));
                        reads.add(new ReadEvent("READ_FILES",files,evidence.size()));
                    } catch(IllegalArgumentException | FlowFailure e) {toolFailure(context,reads,"READ_FILES",files,e);}
                } else if("READ_METHODS".equals(decision.action())) {
                    require(remainingMethodReads>0,"定向方法读取预算已用完，请说明具体取证缺口");
                    require(decision.files()!=null && !decision.files().isEmpty() && decision.files().size()<=3,"每次选择一至三个 文件路径#方法名");
                    var targets=new LinkedHashSet<String>();
                    for(String target:decision.files()) {
                        require(target!=null && target.matches(".+\\.java#[A-Za-z_$][A-Za-z0-9_$]*"),"方法格式应为文件路径#方法名");
                        String file=resolveFile(target.substring(0,target.lastIndexOf('#')),inventory.files());
                        require(file!=null,"方法文件不属于当前版本目录");
                        targets.add(file+target.substring(target.lastIndexOf('#')));
                    }
                    // A prior body may have been evicted from the model packet. Re-reading it
                    // restores its priority; the shared method-read budget still bounds repeats.
                    try {
                        var evidence=catalog.readMethods(scope,List.copyOf(targets));
                        require(evidence.stream().anyMatch(s->"METHOD_CODE".equals(s.kind())) && evidence.stream().allMatch(s->Set.of("METHOD_CODE","FIELD_CODE").contains(s.kind()) && targets.stream().anyMatch(t->t.startsWith(s.filePath()+"#"))),"方法源码与读取请求不一致");
                        addSources(evidence,scope,allowedProjects,sources,inputBudget);
                        reads.add(new ReadEvent("READ_METHODS",List.copyOf(targets),evidence.size()));
                    } catch(IllegalArgumentException | FlowFailure e) {toolFailure(context,reads,"READ_METHODS",List.copyOf(targets),e);}
                } else throw new IllegalArgumentException("动作只能为 LIST_TREE、SEARCH_TEXT、READ_FILE、READ_API、SEARCH_FILES、READ_FILES、READ_METHODS 或 DONE");
                context.remove("correction");stage.accepted();
            } catch(IllegalArgumentException | FlowFailure invalid) {
                model.recordFormatInvalid("API_TEST_DESIGN",selectedModel,"source-exploration@2");
                boolean retry=stage.repair(response,Decision.class,invalid,Set.of("DONE","SAVE_ITEMS").contains(action)?"SEMANTIC":"TOOL_ARGUMENT",context);
                progress.accept(new Result("PAUSED",invalid.getMessage(),scope,List.copyOf(items.values()),List.of(),List.copyOf(sources.values()),List.copyOf(reads)));
                if(!retry)throw invalid;
            }
        }
        throw new FlowFailure(FlowFailure.Code.MODEL_RESPONSE_INVALID,null,"测试规划未能在取证预算内完成，请重试；未执行业务请求");
    }
    private static void toolFailure(Map<String,Object> context,List<ReadEvent> reads,String action,List<String> targets,RuntimeException error) {
        if(Thread.currentThread().isInterrupted())throw error;
        var feedback=Map.of("status","UNRESOLVED","issue",SourceToolIssue.describe(error,String.join(",",targets)));
        context.put("toolResult",feedback);reads.add(new ReadEvent(action+"_ERROR",targets,0,null,feedback));
    }
    static int investigationBudget(int modelBudget,int configuredCap) {
        int budget=io.yuan.octopus.infra.common.ModelContextLimits.inputTokens(modelBudget);
        return configuredCap>0?Math.min(budget,configuredCap):budget;
    }
    /** Keep complete evidence in the artifact, but bound the model packet including catalog and history. */
    static void fitContext(Map<String,Object> context) {
        int budget=context.get("contextTokenBudget") instanceof Number n?Math.max(1024,n.intValue()):io.yuan.octopus.infra.common.ModelContextLimits.defaultInputTokens();
        var evidence=(List<RepositoryCatalogClient.SourceEvidence>)context.get("sources");
        if(evidence!=null && !evidence.isEmpty()) {
            var index=new ArrayList<>(evidence.stream().map(s->Map.of("id",s.id(),"path",s.filePath(),"startLine",s.lineStart(),"endLine",s.lineEnd(),"kind",s.kind())).toList());
            int omitted=0;
            while(index.size()>1 && io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(index)>budget/6) {index.removeFirst();omitted++;}
            context.put("evidenceIndex",index);
            context.put("omittedEvidenceIndexEntries",omitted);
            if(io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context)>budget) {
                var compact=new ArrayList<>(evidence.stream().map(s->excerpt(s,0)).toList());
                context.put("sources",compact);
                // Empty source envelopes duplicate evidenceIndex and can exhaust the packet by
                // themselves after several batches. Keep omitted bodies only in that index.
                boolean sparse=io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context)>budget*0.6;
                if(sparse)compact.clear();
                int remaining=budget-io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context)-1000;
                // Keep targeted reads and recent evidence; older full texts remain in the checkpoint.
                var order=java.util.stream.IntStream.range(0,evidence.size()).boxed().sorted(Comparator
                        .<Integer>comparingInt(i->Set.of("METHOD_CODE","FIELD_CODE","SOURCE_LINES").contains(evidence.get(i).kind())?0:1)
                        .thenComparing(Comparator.reverseOrder())).toList();
                for(int i:order) {
                    var original=evidence.get(i);int low=0,high=original.text().length();
                    int envelope=sparse?io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(excerpt(original,0))+1:0;
                    int available=remaining-envelope;
                    if(sparse && available<=0)continue;
                    while(low<high) {
                        int middle=(low+high+1)/2;
                        if(io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(original.text().substring(0,middle))<=available)low=middle;else high=middle-1;
                    }
                    if(sparse) {if(low==0)continue;compact.add(excerpt(original,low));}
                    else compact.set(i,excerpt(original,low));
                    remaining-=envelope+io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(original.text().substring(0,low));
                }
                context.put("contextWarning","正文和索引按估算 token 预算优先保留定向和近期证据；完整证据仍在检查点中。evidenceIndex 仅列出本次可展示的近期坐标，旧坐标可能被省略；可用 READ_FILE 或 READ_METHODS 补读。未展示的正文不能凭摘要补造事实。");
            }
        }
        int estimated=io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context);
        require(estimated<=budget,"测试规划上下文超过 token 预算，请缩小目标范围；已读取证据仍保存在检查点");
        context.put("estimatedInputTokens",estimated);
    }
    /** Conservative estimate without assuming a provider-specific tokenizer. */
    static int estimatedTokens(String value) {
        return io.yuan.octopus.infra.common.ModelContextLimits.estimateTokens(value);
    }
    private static RepositoryCatalogClient.SourceEvidence excerpt(RepositoryCatalogClient.SourceEvidence source,int length) {
        return new RepositoryCatalogClient.SourceEvidence(source.id(),source.projectId(),source.commitId(),source.filePath(),source.lineStart(),source.lineEnd(),source.kind(),
                source.text().substring(0,length),source.truncated() || length<source.text().length());
    }
    static boolean mentionsRoute(String goal,String path) {
        return java.util.regex.Pattern.compile("(?<![A-Za-z0-9_/{-])"+java.util.regex.Pattern.quote(path)+"(?![A-Za-z0-9_/}-])").matcher(goal).find();
    }
    private void readApi(TestingModel.Operation operation,RepositoryPlanningContext.Scope scope,Set<Long> projects,
                         Map<String,RepositoryCatalogClient.Contract> contracts,Map<String,RepositoryCatalogClient.SourceEvidence> sources,List<ReadEvent> reads,int inputBudget) {
        var impl=operation.implementations().getFirst();
        RepositoryCatalogClient.SourceContext packet;
        try {packet=catalog.sourceContext(impl,operation.method(),operation.path());}
        catch(IllegalArgumentException | FlowFailure e) {
            if(Thread.currentThread().isInterrupted())throw e;
            reads.add(new ReadEvent("READ_API_ERROR",List.of(operation.ref()),0,null,Map.of("status","UNRESOLVED","issue",SourceToolIssue.describe(e,operation.method()+" "+operation.path()))));
            return;
        }
        var c=packet.contract();
        require(c.projectId()==impl.projectId() && scope.commitId().equals(c.commitId()) && scope.branch().equals(c.branch())
                && impl.signature().replaceAll("\\s+","").equals(c.signature().replaceAll("\\s+",""))
                && operation.path().equals(c.path()) && operation.method().equals(c.httpMethod()),"API 源码契约与所选版本不一致");
        addSources(packet.sources(),scope,projects,sources,inputBudget);contracts.put(operation.ref(),c);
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
                                   Set<Long> projects,Map<String,RepositoryCatalogClient.SourceEvidence> sources,int inputBudget) {
        for(var s:evidence) {
            require(scope.commitId().equals(s.commitId()) && projects.contains(s.projectId()),"源码证据不属于所选仓库版本");
            if(!"UNSUPPORTED".equals(s.kind())) {sources.remove(s.id());sources.put(s.id(),s);}
        }
        require(sources.values().stream().mapToInt(s->s.text().length()).sum()<=Math.max(240000L,(long)inputBudget*12),"源码取证已达到检查点存储预算");
    }
    static void validate(Decision d,Set<String> evidence,boolean hasContract) {
        require(hasContract,"必须先通过 READ_API 读取目标 API 契约");
        require(d.reply()!=null && !d.reply().isBlank(),"交付结论不能为空");
        require(d.reply().length()<=6000,"交付结论不能超过 6000 字，请压缩摘要");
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
