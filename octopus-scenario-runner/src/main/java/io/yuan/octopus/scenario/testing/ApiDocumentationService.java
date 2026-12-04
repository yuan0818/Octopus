package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.*;
import java.util.*;
import org.springframework.stereotype.Service;

/** Documentation is generated from the same pinned contracts consumed by planning. */
@Service
public class ApiDocumentationService {
    private final BusinessKnowledgeStore store;
    private final RepositoryPlanningContext repositories;
    private final RepositoryCatalogClient catalog;
    private final ApiContractSnapshotStore snapshots;
    private final IrValidator validator;
    @org.springframework.beans.factory.annotation.Autowired(required=false) ApiDocumentationExploration exploration;
    public ApiDocumentationService(BusinessKnowledgeStore store) { this(store, null, null, null, null); }
    @org.springframework.beans.factory.annotation.Autowired
    public ApiDocumentationService(BusinessKnowledgeStore store, RepositoryPlanningContext repositories,
            RepositoryCatalogClient catalog, ApiContractSnapshotStore snapshots, IrValidator validator) {
        this.store=store; this.repositories=repositories; this.catalog=catalog; this.snapshots=snapshots; this.validator=validator;
    }
    public record GenerateRequest(RepositoryPlanningContext.Scope scope, List<String> operationRefs,String model,String goal,RepositoryPlanningContext.Scope explorationScope,boolean focusGoal) {
        public GenerateRequest(RepositoryPlanningContext.Scope scope,List<String> operationRefs,String model,String goal,RepositoryPlanningContext.Scope explorationScope){this(scope,operationRefs,model,goal,explorationScope,false);}
        public GenerateRequest(RepositoryPlanningContext.Scope scope,List<String> operationRefs){this(scope,operationRefs,null,null,null);}
    }
    public record Entry(Operation operation, String snapshotKey, String snapshotDigest, String status,
                        List<RepositoryCatalogClient.SourceEvidence> sources, List<String> warnings, SourceToolIssue.Detail failure) {
        public Entry(Operation operation,String key,String digest,String status,List<RepositoryCatalogClient.SourceEvidence> sources,List<String> warnings) {this(operation,key,digest,status,sources,warnings,null);}
    }
    public record Generated(String digest, RepositoryPlanningContext.Scope scope, int analyzerRevision,
                            List<Entry> entries, Map<String,Document> documents, List<String> warnings,ApiDocumentationExploration.Report exploration) {
        public Generated(String digest,RepositoryPlanningContext.Scope scope,int analyzerRevision,List<Entry> entries,Map<String,Document> documents,List<String> warnings) {this(digest,scope,analyzerRevision,entries,documents,warnings,null);}
    }
    public Generated document(String digest) { return snapshots.document(digest); }
    public Generated generate(GenerateRequest request) { return generate(request, count -> {}); }
    public Generated generate(GenerateRequest request, java.util.function.IntConsumer progress) {
        return generate(request,progress,r->{});
    }
    public Generated generate(GenerateRequest request,java.util.function.IntConsumer progress,java.util.function.Consumer<ApiDocumentationExploration.Report> explorationProgress) {
        return generate(request,progress,explorationProgress,null);
    }
    public Generated generate(GenerateRequest request,java.util.function.IntConsumer progress,java.util.function.Consumer<ApiDocumentationExploration.Report> explorationProgress,ApiDocumentationExploration.Report checkpoint) {
        require(request != null, "请选择仓库版本或 API 版本");
        var refs = request.operationRefs() == null ? List.<String>of() : request.operationRefs();
        require((request.scope() != null) != !refs.isEmpty(), "请选择仓库版本或 API 版本中的一种范围");
        List<Operation> operations; var warnings = new ArrayList<String>();
        if (request.scope() != null) {
            var resolved = repositories.resolve(request.scope(), "", Set.of());
            operations = request.focusGoal()?targetOperations(resolved.operations(),request.goal()):resolved.operations();
            require((operations.size()<resolved.operations().size()?operations.size():resolved.summary().totalOperations()) <= 300, "当前范围超过 300 个 API，请选择更小的模块范围生成文档");
            warnings.addAll(resolved.summary().warnings());
        } else {
            require(refs.size() <= 300, "一次最多生成 300 个 API 的文档");
            operations = refs.stream().distinct().map(store::operation).toList();
        }
        require(!operations.isEmpty(), "所选版本没有可生成文档的 API，请先完成代码分析");
        var entries = new ArrayList<Entry>();
        for(var original:operations) {
            entries.add(resolveEntry(original));
            progress.accept(entries.size());
        }
        entries.sort(Comparator.comparing(e -> e.operation().ref()));
        var groups = new TreeMap<String,List<Operation>>();
        entries.stream().filter(e->e.failure()==null).forEach(e -> groups.computeIfAbsent(e.operation().system()+"/"+e.operation().service(), k -> new ArrayList<>()).add(e.operation()));
        var documents = new TreeMap<String,Document>();
        groups.forEach((service, apis) -> documents.put(service, exportContracts(service, apis)));
        var investigationScope=request.scope()!=null?request.scope():request.explorationScope();
        if(investigationScope==null && exploration!=null)investigationScope=scopeFor(operations);
        var gaps=entries.stream().filter(e->e.failure()!=null).map(Entry::failure).toList();
        var report=exploration==null?null:exploration.investigate(investigationScope,entries.stream().map(Entry::operation).toList(),request.goal(),request.model(),explorationProgress,checkpoint,gaps);
        // Investigations can retry an unavailable contract. Reuse only facts now accepted by the same validator.
        if(report!=null && report.reads().stream().anyMatch(r->"READ_API".equals(r.action()) && r.sourceCount()>0)) {
            for(int i=0;i<entries.size();i++)if(entries.get(i).failure()!=null)entries.set(i,resolveEntry(entries.get(i).operation()));
            groups.clear();documents.clear();
            entries.stream().filter(e->e.failure()==null).forEach(e->groups.computeIfAbsent(e.operation().system()+"/"+e.operation().service(),k->new ArrayList<>()).add(e.operation()));
            groups.forEach((service,apis)->documents.put(service,exportContracts(service,apis)));
        }
        long unresolved=entries.stream().filter(e->e.failure()!=null).count();
        if(unresolved>0)warnings.add(unresolved+" 个 API 尚未建立源码契约，已隔离并保留补查原因；其余 API 的文档可独立使用");
        if(report!=null)groups.forEach((service,apis)->documents.put(service,withExploration(documents.get(service),report,apis)));
        if(report!=null && !report.state().equals("COMPLETE"))warnings.add("跨模块源码探索尚有缺口，请查看探索记录和未解析项；声明契约与探索覆盖分别记录");
        var generated = new Generated(null, request.scope(), ApiContractSnapshotStore.ANALYZER_REVISION,
                List.copyOf(entries), documents, List.copyOf(warnings),report);
        return snapshots.saveDocument(new Generated(digest(generated), generated.scope(), generated.analyzerRevision(), generated.entries(), generated.documents(), generated.warnings(),report));
    }
    static List<Operation> targetOperations(List<Operation> operations,String goal) {
        if(goal==null || goal.isBlank())return operations;
        var targets=operations.stream().filter(o->ApiTestPlanningService.mentionsRoute(goal,o.path())).toList();
        return targets.isEmpty()?operations:targets;
    }
    private Entry resolveEntry(Operation original) {
        try {
            Operation operation = original;
            ApiContractSnapshotStore.Snapshot facts = null;
            var issues = new ArrayList<String>();
            if (Set.of("ANALYZED_CODE", "ENDPOINT", "CODE_CONTRACT").contains(original.source().kind()) && original.implementations().size() == 1
                    && (original.requestSchema() == null || original.responseSchema() == null || "CODE_CONTRACT".equals(original.source().kind()))) {
                facts = catalog.contractSnapshot(original.implementations().getFirst(), original.method(), original.path());
                boolean derived = "CODE_CONTRACT".equals(original.source().kind());
                var contract = facts.context().contract();
                var inputs = new LinkedHashMap<>(contract.inputs());
                original.inputs().forEach((key, port) -> {
                    boolean inferred = "ANALYZED_CODE".equals(original.source().kind()) && original.requestSchema() == null
                            && "path".equals(port.location()) && "string".equals(port.type()) && original.path().contains("{"+port.name()+"}");
                    require(derived || inferred || !inputs.containsKey(key) || port.equals(inputs.get(key)), "原输入端口与代码契约冲突，请先检查接口配置");
                    inputs.putIfAbsent(key, port);
                });
                operation = CodeOperationFactory.withContract(original, inputs,
                        derived || original.requestSchema() == null ? contract.requestSchema() : original.requestSchema(),
                        derived || original.responseSchema() == null ? contract.responseSchema() : original.responseSchema());
                issues.addAll(facts.context().contract().warnings()); issues.addAll(facts.context().warnings());
            }
            require(operation.requestSchema() != null && operation.responseSchema() != null && !operation.responseSchema().isEmpty(),
                    original.method() + " " + original.path() + " 无可用契约，请关联唯一实现版本或导入 API 文档");
            validator.validateOperation(operation); operation = store.saveOperation(operation);
            boolean partial = unresolved(operation.requestSchema()) || unresolved(operation.responseSchema());
            return new Entry(operation, facts == null ? null : facts.key(), facts == null ? null : facts.digest(),
                    partial ? "PARTIAL" : "COMPLETE", facts == null ? List.of() : facts.context().sources(), issues.stream().distinct().toList());
        } catch(IllegalArgumentException | FlowFailure e) {
            if(Thread.currentThread().isInterrupted())throw e;
            var issue=SourceToolIssue.describe(e,original.method()+" "+original.path());
            return new Entry(original,null,null,"UNRESOLVED",List.of(),List.of(issue.message()),issue);
        }
    }
    static Document withExploration(Document document,ApiDocumentationExploration.Report report,List<Operation> operations) {
        var refs=operations.stream().map(Operation::ref).collect(java.util.stream.Collectors.toSet());
        var findings=report.findings().stream().filter(f->f.operationRefs().isEmpty() || f.operationRefs().stream().anyMatch(refs::contains)).toList();
        var value=new LinkedHashMap<>(document.openApi());
        var extension=new LinkedHashMap<String,Object>();extension.put("state",report.state());extension.put("scope",report.scope());extension.put("summary",report.summary());
        extension.put("checks",report.checks()==null?List.of():report.checks());extension.put("findings",findings);extension.put("questions",report.questions());extension.put("sources",report.sources().stream().map(s->Map.of("id",s.id(),"filePath",s.filePath(),"commitId",s.commitId(),"lineStart",s.lineStart(),"lineEnd",s.lineEnd())).toList());
        value.put("x-octopus-repository-exploration",extension);
        return new Document(hash(value),value,document.warnings());
    }
    private RepositoryPlanningContext.Scope scopeFor(List<Operation> operations) {
        var implementations=operations.stream().flatMap(o->o.implementations().stream()).toList();
        if(implementations.isEmpty() || implementations.stream().map(Implementation::commitId).distinct().count()!=1 || implementations.stream().map(Implementation::branch).distinct().count()!=1)return null;
        var projects=implementations.stream().map(Implementation::projectId).collect(java.util.stream.Collectors.toSet());
        var matches=catalog.scopes().stream().filter(s->s.modules().stream().map(RepositoryCatalogClient.Module::projectId).toList().containsAll(projects)).toList();
        return matches.size()==1?new RepositoryPlanningContext.Scope(matches.getFirst().key(),List.of(),implementations.getFirst().branch(),implementations.getFirst().commitId()):null;
    }
    static String digest(Generated document) {
        var value = new LinkedHashMap<String,Object>(); value.put("scope", document.scope()); value.put("analyzerRevision", document.analyzerRevision());
        value.put("entries", document.entries()); value.put("documents", document.documents()); value.put("warnings", document.warnings());
        if(document.exploration()!=null)value.put("exploration",document.exploration());
        return hash(value);
    }
    private static boolean unresolved(Object value) {
        if (value instanceof Map<?,?> map) return Boolean.TRUE.equals(map.get("x-octopus-unresolved")) || map.values().stream().anyMatch(ApiDocumentationService::unresolved);
        return value instanceof List<?> list && list.stream().anyMatch(ApiDocumentationService::unresolved);
    }
    public record ExportRequest(String title,List<String> operationRefs) {}
    public record Document(String digest,Map<String,Object> openApi,List<String> warnings) {}
    public Document export(ExportRequest request) {
        require(request.operationRefs()!=null && !request.operationRefs().isEmpty() && request.operationRefs().size()<=1000,"请选择 1–1000 个 API 版本");
        return exportContracts(request.title(),request.operationRefs().stream().distinct().map(store::operation).toList());
    }
    static Document exportContracts(String title,List<Operation> operations) {
        Map<String,Object> paths=new TreeMap<>();List<String> warnings=new ArrayList<>();
        Set<String> services=new HashSet<>();operations.forEach(o->services.add(o.system()+"."+o.service()));
        require(services.size()==1,"OpenAPI 导出需选择同一个服务，避免同路径接口混淆");
        for(var operation:operations) {
            require(operation.requestSchema()!=null && operation.responseSchema()!=null,"API 契约不完整，不能发布："+operation.ref());
            @SuppressWarnings("unchecked") var path=(Map<String,Object>)paths.computeIfAbsent(operation.path(),k->new TreeMap<>());
            require(!path.containsKey(operation.method().toLowerCase(Locale.ROOT)),"同路径方法存在多个版本，请明确选择："+operation.path());
            Map<String,Object> item=new LinkedHashMap<>();
            String prefix=operation.system()+"."+operation.service()+".";
            item.put("operationId",operation.operationId().startsWith(prefix)?operation.operationId().substring(prefix.length()):operation.operationId());
            item.put("x-octopus-revision",operation.revision());item.put("x-octopus-source",operation.source());
            item.put("x-octopus-implementations",operation.implementations());
            List<Object> parameters=new ArrayList<>();
            var schemas=operation.requestSchema().get("x-octopus-parameters") instanceof Map<?,?> map?map:Map.of();
            Map<String,Object> bodyProperties=new TreeMap<>();List<String> required=new ArrayList<>();
            for(var entry:operation.inputs().entrySet()) {
                var port=entry.getValue();
                if("body".equals(port.location())) {
                    if(!"$".equals(port.name())) {
                        var properties=operation.requestSchema().get("properties") instanceof Map<?,?> p?p:Map.of();
                        bodyProperties.put(port.name(),properties.containsKey(port.name())?properties.get(port.name()):Map.of("type",port.type()));
                        if(port.required()) required.add(port.name());
                    }
                    continue;
                }
                Map<String,Object> parameter=new LinkedHashMap<>();parameter.put("name",port.name());parameter.put("in",port.location());parameter.put("required",port.required());
                parameter.put("schema",schemas.containsKey(entry.getKey())?schemas.get(entry.getKey()):Map.of("type",port.type()));
                if(port.prefix()!=null) parameter.put("x-octopus-prefix",port.prefix());
                parameters.add(parameter);
            }
            if(!parameters.isEmpty()) item.put("parameters",parameters);
            var bodyPorts=operation.inputs().values().stream().filter(p->"body".equals(p.location())).toList();
            if(!bodyPorts.isEmpty()) {
                var schema=new LinkedHashMap<>(operation.requestSchema());schema.remove("x-octopus-parameters");
                if(bodyPorts.stream().noneMatch(p->"$".equals(p.name()))) {
                    if(schema.get("properties") instanceof Map<?,?> declared) declared.forEach((name,property)->bodyProperties.put(String.valueOf(name),property));
                    if(schema.get("required") instanceof List<?> declared) declared.forEach(name->{if(!required.contains(String.valueOf(name)))required.add(String.valueOf(name));});
                    schema.put("type","object");schema.put("properties",bodyProperties);schema.put("required",required);
                }
                boolean bodyRequired=operation.requestSchema().get("x-octopus-request-body-required") instanceof Boolean declared
                        ? declared : bodyPorts.stream().anyMatch(Port::required);
                item.put("requestBody",Map.of("required",bodyRequired,"content",Map.of("application/json",Map.of("schema",schema))));
            }
            Map<String,Object> responses=new TreeMap<>();
            operation.responseSchema().forEach((status,schema)->{
                require(status.matches("[1-5][0-9]{2}|default"),"响应必须明确状态码或 default");
                boolean noBody=schema instanceof Map<?,?> map && "null".equals(map.get("type"));
                responses.put(status,noBody?Map.of("description","No response body"):Map.of("description","Contract response","content",Map.of("application/json",Map.of("schema",schema))));
            });
            require(!responses.isEmpty(),"API 缺少响应契约："+operation.ref());item.put("responses",responses);
            if(operation.securityProfile()!=null) warnings.add(operation.ref()+" 的运行时认证扩展需单独配置，不包含凭据");
            path.put(operation.method().toLowerCase(Locale.ROOT),item);
        }
        Map<String,Object> document=Map.of("openapi","3.1.0","info",Map.of("title",title==null||title.isBlank()?"API contracts":title,"version","snapshot"),
                "paths",paths,"x-octopus-capability-scope","JSON bodies; scalar path/query/header parameters; explicit status responses");
        return new Document(hash(document),document,warnings);
    }
    public record Difference(String path,Object before,Object after) {}
    public List<Difference> compare(String before,String after) {
        List<Difference> result=new ArrayList<>();
        diff("",GSON.toJsonTree(store.operation(before)),GSON.toJsonTree(store.operation(after)),result);
        return result;
    }
    private static void diff(String path,com.google.gson.JsonElement before,com.google.gson.JsonElement after,List<Difference> result) {
        if(Objects.equals(before,after)) return;
        if(before!=null && after!=null && before.isJsonObject() && after.isJsonObject()) {
            Set<String> keys=new TreeSet<>(before.getAsJsonObject().keySet());keys.addAll(after.getAsJsonObject().keySet());
            for(String key:keys) diff(path+"/"+key,before.getAsJsonObject().get(key),after.getAsJsonObject().get(key),result);
        } else result.add(new Difference(path,before==null?null:GSON.fromJson(before,Object.class),after==null?null:GSON.fromJson(after,Object.class)));
    }
}
