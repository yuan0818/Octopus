package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Static test-design coverage is separate from runtime reachability and execution verdicts. */
public final class PrecisionTestAssessment {
    public record Requirement(String id,String title,String category,String state,List<String> operations,
                              List<String> properties,List<String> matchedCases,List<String> evidenceIds,List<String> gaps) {}
    public record Decision(String flowId,int revision,String pointId,String title,boolean selected,String reason,List<String> requirements) {
        public String key(){return flowId+"@"+revision+"#"+pointId;}
    }
    public record ChangeCoverage(String path,String state,List<String> designItems,String reason) {}
    public record Report(String state,String digest,RepositoryPlanningContext.Scope scope,String baseCommitId,
                         BusinessTestImpactBridge.Impact impact,ApiTestPlanningService.Result design,
                         List<Requirement> requirements,List<Decision> decisions,List<ChangeCoverage> changes,List<String> unknowns,List<Map<String,Object>> comparison) {}
    private PrecisionTestAssessment() {}
    public static String key(BusinessTestImpactBridge.AffectedPoint p){return p.flowId()+"@"+p.flowRevision()+"#"+p.testPointId();}
    public static List<Map<String,Object>> changedFiles(BusinessTestImpactBridge.Impact impact) {
        if(impact.codeImpact().get("changedFiles") instanceof List<?> files)
            return files.stream().filter(Map.class::isInstance).map(v->(Map<String,Object>)v).toList();
        return List.of();
    }
    static Set<String> affectedRoutes(BusinessTestImpactBridge.Impact impact) {
        var routes=new TreeSet<>(impact.unmappedEndpoints());
        if(impact.codeImpact().get("evidence") instanceof List<?> evidence)for(var raw:evidence)
            if(raw instanceof Map<?,?> e && e.get("endpoint") instanceof Map<?,?> ep)routes.add(ep.get("httpMethod")+" "+ep.get("path"));
        return routes;
    }
    public static Report evaluate(RepositoryPlanningContext.Scope scope,String base,BusinessTestImpactBridge.Impact impact,
                                  ApiTestPlanningService.Result design,List<FlowRevision> flows,Map<String,Operation> operations) {
        return evaluate(scope,base,impact,design,flows,operations,List.of());
    }
    public static Report evaluate(RepositoryPlanningContext.Scope scope,String base,BusinessTestImpactBridge.Impact impact,
                                  ApiTestPlanningService.Result design,List<FlowRevision> flows,Map<String,Operation> operations,List<Map<String,Object>> comparison) {
        Set<String> selected=new LinkedHashSet<>();impact.testPoints().forEach(p->selected.add(key(p)));
        var requirements=new ArrayList<Requirement>();var coveredBy=new LinkedHashMap<String,List<String>>();
        for(var item:design.testItems()) {
            var matches=new ArrayList<String>();var properties=new TreeSet<String>();var refs=new TreeSet<String>();
            if(item.execution()!=null && item.blockingGaps().isEmpty() && Set.of("API","INTEGRATION").contains(item.automation())) {
                for(var call:item.execution().calls()) {refs.add(call.operationRef());for(var check:call.checks())properties.add(PropertyAssertions.target(new Assertion(check.id(),check.kind(),check.path(),CaseDesign.value(check.expectedJson()))));}
                for(var revision:flows) if("CONFIRMED".equals(revision.status()))for(var point:revision.definition().testPoints())
                    if(covers(revision.definition(),point,item.execution(),operations,scope)) {
                        String k=revision.definition().flowId()+"@"+revision.definition().revision()+"#"+point.id();matches.add(k);
                        coveredBy.computeIfAbsent(k,x->new ArrayList<>()).add(item.id());selected.add(k);
                    }
            }
            boolean executable=item.execution()!=null && Set.of("API","INTEGRATION").contains(item.automation()) && item.blockingGaps().isEmpty();
            requirements.add(new Requirement(item.id(),item.title(),item.category(),!matches.isEmpty()?"COVERED":executable?"GAP":"UNRESOLVED",
                    List.copyOf(refs),List.copyOf(properties),List.copyOf(matches),item.evidenceIds(),item.blockingGaps()));
        }
        var decisions=new ArrayList<Decision>();
        for(var revision:flows)if("CONFIRMED".equals(revision.status()))for(var point:revision.definition().testPoints()) {
            var f=revision.definition();String k=f.flowId()+"@"+f.revision()+"#"+point.id();var covers=coveredBy.getOrDefault(k,List.of());
            String reason=!covers.isEmpty()?"契约兼容，输入条件、响应分支和具体属性预期匹配目标版本的源码设计；复用既有固定用例版本"
                    :impact.testPoints().stream().filter(p->key(p).equals(k)).map(BusinessTestImpactBridge.AffectedPoint::reason).findFirst()
                    .orElse("当前所选版本的影响证据与测试设计未关联此用例；这不证明该用例永远无需执行");
            decisions.add(new Decision(f.flowId(),f.revision(),point.id(),f.name()+" / "+point.title(),selected.contains(k),reason,List.copyOf(covers)));
        }
        var unknowns=new ArrayList<String>();
        if(!"STATIC_GRAPH".equals(impact.codeImpact().get("coverage")))unknowns.add("静态影响范围不完整，已扩大候选范围；不能证明所有受影响逻辑均已识别");
        if(impact.codeImpact().get("warnings") instanceof List<?> warnings)warnings.forEach(w->unknowns.add(String.valueOf(w)));
        if(!"DRAFT".equals(design.state()) && !"READY".equals(design.state()))unknowns.add("源码调查未完整结束："+design.state());
        unknowns.addAll(design.questions());
        var designedRoutes=new HashSet<String>();
        requirements.stream().flatMap(r->r.operations().stream()).map(operations::get).filter(Objects::nonNull).forEach(o->designedRoutes.add(o.method()+" "+o.path()));
        for(String route:affectedRoutes(impact))if(!designedRoutes.contains(route))unknowns.add("受影响入口尚无可执行的行为设计："+route);
        var changes=new ArrayList<ChangeCoverage>();
        for(var file:changedFiles(impact)) {
            String path=Objects.toString(file.get("path"),"");
            var fileSources=design.sources().stream().filter(s->scope.commitId().equals(s.commitId()) && sameFile(path,s.filePath()) && usable(s,design.reads()) && !Set.of("SOURCE_INDEX","UNSUPPORTED").contains(s.kind())).toList();
            Set<String> ids=new HashSet<>();fileSources.forEach(s->ids.add(s.id()));
            var items=design.testItems().stream().filter(i->i.evidenceIds().stream().anyMatch(ids::contains)).map(ApiTestPlanningService.Item::id).toList();
            boolean known=!items.isEmpty();
            if(file.get("ranges") instanceof List<?> ranges)for(Object raw:ranges) {
                var bounds=GSON.toJsonTree(raw).getAsJsonArray();int start=bounds.get(0).getAsInt(),end=bounds.get(1).getAsInt();
                if(start>0 && end>=start && fileSources.stream().noneMatch(source->source.lineStart()<=start && source.lineEnd()>=end && design.testItems().stream().anyMatch(item->item.evidenceIds().contains(source.id()))))known=false;
            }
            changes.add(new ChangeCoverage(path,known?"SOURCE_DESIGN":"UNASSESSED",items,known?"已读取目标版本源码并关联测试设计；运行触达尚未采集":"尚无直接关联的源码测试设计，保留为范围缺口"));
            if(!known)unknowns.add("变更文件尚未建立源码到测试设计的关联："+path);
        }
        {
            for(var read:comparison)if(read.containsKey("issue"))unknowns.add("变更对比源码读取未完成："+read.get("path")+" @ "+read.get("commitId"));
            for(var file:changedFiles(impact))if(!"ADD".equals(file.get("changeType"))) {
                String path=Objects.toString(file.get("oldPath"),Objects.toString(file.get("path"),""));
                boolean found=comparison.stream().filter(c->c.get("source")!=null).map(c->read(c.get("source"),RepositoryCatalogClient.SourceEvidence.class)).anyMatch(source->base.equals(source.commitId()) && sameFile(path,source.filePath()));
                if(!found)unknowns.add("基线变更源码尚未读取："+path);
            }
        }
        if(requirements.isEmpty())unknowns.add("没有形成可审阅的业务测试要求，不能据此判定无需测试");
        String state=unknowns.isEmpty() && requirements.stream().allMatch(r->r.state().equals("COVERED"))?"COVERED":"PARTIAL";
        var distinct=unknowns.stream().distinct().toList();
        String digest=hash(List.of(scope,base,impact,design,requirements,decisions,changes,distinct,comparison));
        return new Report(state,digest,scope,base,impact,design,List.copyOf(requirements),List.copyOf(decisions),List.copyOf(changes),distinct,List.copyOf(comparison));
    }
    static boolean usable(RepositoryCatalogClient.SourceEvidence source,List<ApiTestPlanningService.ReadEvent> reads) {
        if(!source.truncated())return true;
        // Pagination does not truncate the returned lines. Character-limit warnings do.
        return "SOURCE_LINES".equals(source.kind()) && reads.stream().anyMatch(event-> {
            var data=GSON.toJsonTree(event.result());if(!data.isJsonObject())return false;var feedback=data.getAsJsonObject();
            return feedback.has("evidenceId") && source.id().equals(feedback.get("evidenceId").getAsString()) && feedback.has("warnings") && feedback.get("warnings").isJsonArray() && feedback.getAsJsonArray("warnings").isEmpty();
        });
    }
    static boolean sameFile(String a,String b){return a!=null && b!=null && (a.equals(b) || b.replace('\\','/').endsWith("/"+a));}
    /** Conservative matching: preserve call order, input conditions, context provenance and independent oracles. */
    static boolean covers(Flow flow,TestPoint point,CaseDesign design,Map<String,Operation> operations,RepositoryPlanningContext.Scope scope) {
        try {
            var calls=flow.steps()==null?flow.nodes():OrderedFlows.prefix(flow,point).stream().flatMap(s->s.calls().stream()).toList();
            if(calls.size()!=design.calls().size())return false;
            var variables=new HashMap<String,String>();boolean business=false;
            for(int i=0;i<calls.size();i++) {
                var actual=calls.get(i);var expected=design.calls().get(i);
                var op=operations.get(actual.operationRef());var target=operations.get(expected.operationRef());
                if(op==null || target==null || !op.method().equals(target.method()) || !op.path().equals(target.path())
                        || !Objects.equals(op.system(),target.system()) || !Objects.equals(op.service(),target.service())
                        || !Objects.equals(op.securityProfile(),target.securityProfile()) || !canonical(op.requiresCapabilities()).equals(canonical(target.requiresCapabilities()))
                        || !canonical(op.inputs()).equals(canonical(target.inputs())) || !canonical(op.requestSchema()).equals(canonical(target.requestSchema()))
                        || !canonical(op.responseSchema()).equals(canonical(target.responseSchema()))
                        || target.implementations().stream().noneMatch(t->scope.branch().equals(t.branch()) && scope.commitId().equals(t.commitId())
                        && op.implementations().stream().anyMatch(impl->t.projectId()==impl.projectId() && t.branch().equals(impl.branch()) && t.signature().equals(impl.signature()))))return false;
                var inputs=new HashMap<>(actual.inputs());inputs.putAll(point.inputOverrides().getOrDefault(actual.id(),Map.of()));
                if(!inputs.keySet().equals(expected.inputs().stream().map(CaseDesign.Input::port).collect(java.util.stream.Collectors.toSet())))return false;
                for(var input:expected.inputs()) {
                    Object value=CaseDesign.value(input.valueJson());if("context".equals(input.source()))value=variables.getOrDefault(String.valueOf(value),String.valueOf(value));
                    if(!canonical(new Binding(input.source(),value)).equals(canonical(inputs.get(input.port()))))return false;
                }
                var checks=point.assertions().getOrDefault(actual.id(),List.of());
                if(checks.stream().noneMatch(a->a.kind().equals("STATUS_EQUALS") && a.expected() instanceof Number n && n.intValue()==expected.expectedStatus()))return false;
                for(var check:expected.checks()) {
                    var oracle=new Assertion(check.id(),check.kind(),check.path(),CaseDesign.value(check.expectedJson()));
                    if(!"JSON_EXISTS".equals(check.kind()))business=true;
                    if(checks.stream().noneMatch(a->equivalent(a,oracle,variables,op,target,expected.expectedStatus())))return false;
                }
                // Container existence and HTTP status alone do not prove the changed business behavior.
                for(var output:expected.outputs()) {
                    var producer=actual.outputs().stream().filter(o->o.path().equals(output.path()) && o.type().equals(output.type())).findFirst();
                    if(producer.isEmpty())return false;variables.put(output.key(),producer.get().key());
                }
            }
            return business;
        }catch(IllegalArgumentException invalid){return false;}
    }
    static boolean equivalent(Assertion actual,Assertion expected,Map<String,String> variables,Operation op,Operation target,int status) {
        if(!actual.kind().equals(expected.kind()))return false;
        try {
            String a=bodyPath(PropertyAssertions.target(actual),op,status),b=bodyPath(PropertyAssertions.target(expected),target,status);
            Object av=actual.expected(),bv=expected.expected();
            if(ContextAssertions.supports(actual.kind())) {
                var ar=ContextAssertions.reference(av);var br=ContextAssertions.reference(bv);
                av=List.of(ar.key(),ar.type());bv=List.of(variables.getOrDefault(br.key(),br.key()),br.type());
            }
            return a.equals(b) && canonical(av).equals(canonical(bv));
        }catch(IllegalArgumentException invalid){return false;}
    }
    static String bodyPath(String path,Operation operation,int status) {
        Object schema=operation.responseSchema()==null?null:operation.responseSchema().get(String.valueOf(status));
        boolean literalBody=schema instanceof Map<?,?> m && m.get("properties") instanceof Map<?,?> props && props.containsKey("body");
        return !literalBody && (path.equals("$.body") || path.startsWith("$.body.") || path.startsWith("$.body["))?"$"+path.substring(6):path;
    }
}
