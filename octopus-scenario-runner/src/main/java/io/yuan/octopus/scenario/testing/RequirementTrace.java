package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;

/** Frozen clause-to-assertion bindings; only actual assertion evidence determines their outcome. */
public final class RequirementTrace {
    private RequirementTrace() {}
    public record Binding(String clauseRef,String callId,List<String> checkIds,String explanation,String implementationConflict) {}
    public record Check(String callId,String operationRef,String checkId,String kind,String path,Object expected,String result,List<JmeterProcessExecutor.CheckEvidence> observations) {}
    public record Row(Requirements.ClauseEvidence clause,String state,List<Check> checks,List<String> conflicts) {}
    public record Report(String state,Requirements.Snapshot snapshot,List<Row> clauses) {}
    static Requirements.Snapshot snapshot(List<ApiTestPlanningService.ReadEvent> reads) {
        return reads.stream().filter(r->r.action().equals("LOAD_REQUIREMENTS")).findFirst().map(r->read(r.result(),Requirements.Snapshot.class)).orElse(null);
    }
    static ApiTestPlanningService.Item attach(ApiTestPlanningService.Item item,Requirements.Snapshot snapshot) {
        if(item.execution()==null)return item;
        var d=item.execution();var refs=d.calls().stream().map(CaseDesign.Call::operationRef).collect(java.util.stream.Collectors.toSet());
        var clauses=snapshot.clauses().stream().filter(c->c.operationRefs().stream().anyMatch(refs::contains)).toList();
        var frozen=new Requirements.Snapshot(snapshot.scope(),clauses.isEmpty()?"NOT_LINKED":"LINKED",clauses);
        var execution=new CaseDesign(d.calls(),d.storageChecks(),d.storageReviews(),d.requirementChecks()==null?List.of():d.requirementChecks(),frozen);
        validate(execution);
        return new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),execution,item.gaps());
    }
    static void validate(CaseDesign d) {
        var bindings=d.requirementChecks()==null?List.<Binding>of():d.requirementChecks();
        require(bindings.size()<=200,"需求断言关联过多");
        if(d.requirementSnapshot()==null){require(bindings.isEmpty(),"需求断言缺少固定版本快照");return;}
        var seen=new HashSet<String>();
        for(var b:bindings) {
            require(b!=null && b.clauseRef()!=null && b.callId()!=null && b.checkIds()!=null && !b.checkIds().isEmpty() && b.explanation()!=null && !b.explanation().isBlank() && b.explanation().length()<=2000 && b.implementationConflict()!=null && b.implementationConflict().length()<=2000,"需求关联需要条款、调用、检查项及说明");
            var clause=d.requirementSnapshot().clauses().stream().filter(c->c.ref().equals(b.clauseRef())).findFirst().orElseThrow(()->new IllegalArgumentException("引用了未加载的需求条款："+b.clauseRef()));
            var call=d.calls().stream().filter(c->c.id().equals(b.callId())).findFirst().orElseThrow(()->new IllegalArgumentException("需求关联的调用不存在"));
            require(clause.operationRefs().contains(call.operationRef()),"需求条款未关联该 API");
            for(String check:b.checkIds())require(check!=null && (check.equals("status") || call.checks().stream().anyMatch(c->c.id().equals(check))) && seen.add(b.clauseRef()+"/"+b.callId()+"/"+check),"需求关联的检查项不存在或重复");
        }
    }
    static void verify(RequirementStore store,CaseDesign design) {
        validate(design);var snapshot=design.requirementSnapshot();if(snapshot==null)return;
        var scope=snapshot.scope();require(scope!=null,"需求快照缺少代码范围");
        for(var c:snapshot.clauses()) {
            var v=store.get(c.requirementId(),c.revision());
            require(v.repositoryKey().equals(scope.repositoryKey()) && v.digest().equals(c.digest()) && c.ref().equals(v.id()+"@"+v.revision()+":"+c.clauseId()),"需求版本或来源快照被修改");
            var clause=v.clauses().stream().filter(x->x.id().equals(c.clauseId())).findFirst().orElseThrow(()->new IllegalArgumentException("需求条款不存在"));
            require(clause.text().equals(c.text()) && v.title().equals(c.title()) && v.sourceType().equals(c.sourceType()) && v.sourceKey().equals(c.sourceKey()) && v.sourceUrl().equals(c.sourceUrl()),"需求原文或来源被修改");
            require(!c.operationRefs().isEmpty(),"需求快照缺少 API 关联");
            for(String op:c.operationRefs())require(v.links().stream().anyMatch(l->l.state().equals("CONFIRMED") && l.operationRef().equals(op) && l.clauseIds().contains(c.clauseId()) && l.scope().branch().equals(scope.branch()) && l.scope().commitId().equals(scope.commitId())),"需求与 API 的版本关联不匹配");
        }
    }
    static List<Binding> bindings(CaseDesign d,String call,String check) {
        return d.requirementChecks()==null?List.of():d.requirementChecks().stream().filter(b->b.callId().equals(call) && b.checkIds().contains(check)).toList();
    }
    static Report report(CaseDesign design,List<JmeterProcessExecutor.Sample> samples) {
        if(design==null || design.requirementSnapshot()==null)return new Report("NOT_LINKED",null,List.of());
        var snapshot=design.requirementSnapshot();var rows=new ArrayList<Row>();
        for(var clause:snapshot.clauses()) {
            var checks=new ArrayList<Check>();var conflicts=new LinkedHashSet<String>();
            for(var b:design.requirementChecks()==null?List.<Binding>of():design.requirementChecks())if(b.clauseRef().equals(clause.ref())) {
                if(!b.implementationConflict().isBlank())conflicts.add(b.implementationConflict());
                var call=design.calls().stream().filter(c->c.id().equals(b.callId())).findFirst().orElseThrow();
                for(String id:b.checkIds()) {
                    var assertion=id.equals("status")?new CaseDesign.Check("status","STATUS_EQUALS",null,canonical(call.expectedStatus())):call.checks().stream().filter(c->c.id().equals(id)).findFirst().orElseThrow();
                    var observations=samples.stream().filter(s->s.label().split(":").length>1 && s.label().split(":")[1].equals(call.id())).flatMap(s->s.checks()==null?java.util.stream.Stream.empty():s.checks().stream()).filter(c->c.id().equals(id)).toList();
                    checks.add(new Check(call.id(),call.operationRef(),id,assertion.kind(),assertion.path(),CaseDesign.value(assertion.expectedJson()),outcome(observations.stream().map(JmeterProcessExecutor.CheckEvidence::result).toList(),"NOT_RUN"),observations));
                }
            }
            rows.add(new Row(clause,outcome(checks.stream().map(Check::result).toList(),"NOT_COVERED"),List.copyOf(checks),List.copyOf(conflicts)));
        }
        return new Report(rows.isEmpty()?"NOT_LINKED":outcome(rows.stream().map(Row::state).toList(),"NOT_COVERED"),snapshot,List.copyOf(rows));
    }
    private static String outcome(List<String> states,String empty) {
        if(states.isEmpty())return empty;
        if(states.contains("FAIL"))return "FAIL";
        if(states.stream().allMatch("PASS"::equals))return "PASS";
        if(states.stream().allMatch("NOT_RUN"::equals))return "NOT_RUN";
        if(states.contains("NOT_COVERED"))return "PARTIAL";
        return "INCONCLUSIVE";
    }
}
