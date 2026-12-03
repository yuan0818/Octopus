package io.yuan.octopus.scenario.testing;

import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import io.yuan.octopus.scenario.generation.CaseGenerationService;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** A durable case index over canonical definitions, without duplicating flow or execution snapshots. */
@Service
public class CaseLibraryService {
    private final BusinessKnowledgeStore store;
    private final BusinessTestScenarioRepository scenarios;
    private final BusinessTestRunRepository runs;
    private final CaseGenerationService generation;
    private final ScenarioPlanner planner;
    public CaseLibraryService(BusinessKnowledgeStore store,BusinessTestScenarioRepository scenarios,BusinessTestRunRepository runs,CaseGenerationService generation,ScenarioPlanner planner) {
        this.store=store;this.scenarios=scenarios;this.runs=runs;this.generation=generation;this.planner=planner;
    }
    public record LatestRun(String id,String state,String verdict,int flowRevision,Instant createdAt) {}
    public record Entry(String flowId,int flowRevision,String pointId,String title,String flowName,String category,String status,List<String> projects,List<String> apis,LatestRun latestRun,CaseSummary summary,boolean hasExecutionVersion) {}
    public record CaseSummary(int stepCount,int callCount,int assertionCount,List<Integer> statusCodes,List<String> checkKinds,List<String> environmentKeys,String scope) {}
    public record Page(List<Entry> items,int total,int page,int size,List<String> projects,List<String> apis) {}
    public record Version(int flowRevision,String status,String contentHash,String confirmedAt) {}
    public record Execution(String scenarioId,int flowRevision,String irHash,Instant createdAt,LatestRun latestRun) {}
    public record Detail(FlowRevision flow,TestPoint point,List<Version> versions,List<Execution> executions,List<RepositoryCatalogClient.SourceEvidence> sources,List<String> warnings) {}
    public record Comparison(String intentId,String action,String pointId,String title) {}
    public record Preview(int targetRevision,String expectedHash,boolean compatible,List<Comparison> items) {}
    public record Adopt(int targetRevision,String expectedHash,List<String> intentIds,Map<String,String> decisions) {}
    public record Adopted(FlowRevision flow,int added,int updated,int skipped,List<String> pointIds) {}
    public record Suggestion(String taskId,String flowId,int flowRevision,String flowName,String state,int pending,int duplicates,String createdAt) {}

    public Page list(String search,String project,String api,String category,String status,int page,int size) {
        require(page>=1 && size>=1 && size<=100,"分页参数无效");
        var ops=new HashMap<String,Operation>();store.operations().forEach(o->ops.put(o.ref(),o));
        var latest=latestFlows();var all=new ArrayList<Entry>();
        for(var f:latest.values()) for(var p:f.definition().testPoints()) {
            var included=f.definition().steps()==null?f.definition().nodes():OrderedFlows.prefix(f.definition(),p).stream().flatMap(s->s.calls().stream()).toList();
            var calls=included.stream().map(c->ops.get(c.operationRef())).filter(Objects::nonNull).toList();
            all.add(new Entry(f.definition().flowId(),f.definition().revision(),p.id(),p.title(),f.definition().name(),CaseLibraryPolicy.category(p),f.status(),
                    calls.stream().map(Operation::system).distinct().sorted().toList(),calls.stream().map(o->o.method()+" "+o.path()).distinct().sorted().toList(),null,summarize(f.definition(),p),false));
        }
        var projects=all.stream().flatMap(e->e.projects().stream()).distinct().sorted().toList();
        var apis=all.stream().flatMap(e->e.apis().stream()).distinct().sorted().toList();
        var filtered=all.stream().filter(e->blank(search) || (e.title()+" "+e.flowName()+" "+String.join(" ",e.apis())).toLowerCase(Locale.ROOT).contains(search.toLowerCase(Locale.ROOT)))
                .filter(e->blank(project)||e.projects().contains(project)).filter(e->blank(api)||e.apis().contains(api))
                .filter(e->blank(category)||e.category().equals(category)).filter(e->blank(status)||e.status().equals(status))
                .sorted(Comparator.comparing(Entry::flowName).thenComparing(Entry::pointId)).toList();
        var items=filtered.stream().skip((long)(page-1)*size).limit(size).map(e->{
            var snapshots=scenarios.findTop500ByFlowIdAndTestPointIdOrderByCreatedAtDesc(e.flowId(),e.pointId());
            return new Entry(e.flowId(),e.flowRevision(),e.pointId(),e.title(),e.flowName(),e.category(),e.status(),e.projects(),e.apis(),runFor(snapshots),e.summary(),snapshots.stream().anyMatch(s->s.flowRevision==e.flowRevision()));
        }).toList();
        return new Page(items,filtered.size(),page,size,projects,apis);
    }
    static CaseSummary summarize(Flow flow,TestPoint point) {
        var groups=flow.steps()==null?null:OrderedFlows.prefix(flow,point);
        var calls=groups==null?flow.nodes():groups.stream().flatMap(g->g.calls().stream()).toList();
        var assertions=calls.stream().flatMap(c->point.assertions().getOrDefault(c.id(),List.of()).stream()).toList();
        var keys=new TreeSet<String>();
        for(var call:calls) {
            var inputs=new HashMap<>(call.inputs());inputs.putAll(point.inputOverrides().getOrDefault(call.id(),Map.of()));
            for(var b:inputs.values())if("environment".equals(b.source())) {
                Object key=b.value() instanceof Map<?,?> m?m.get("key"):b.value();
                if(key instanceof String text)keys.add(text);
            }
        }
        var kinds=new TreeSet<String>();assertions.stream().map(Assertion::kind).filter(k->!"STATUS_EQUALS".equals(k)).forEach(kinds::add);
        int comparisons=groups==null?0:groups.stream().mapToInt(g->g.assertions().size()).sum();
        if(comparisons>0)kinds.add("CALL_COMPARE");
        String scope=point.endAtStepRef()==null||groups==null?"完整流程":"执行至第 "+groups.size()+" 步";
        return new CaseSummary(groups==null?calls.size():groups.size(),calls.size(),assertions.size()+comparisons,
                assertions.stream().filter(a->"STATUS_EQUALS".equals(a.kind())&&a.expected() instanceof Number).map(a->((Number)a.expected()).intValue()).distinct().sorted().toList(),
                List.copyOf(kinds),List.copyOf(keys),scope);
    }
    public Detail detail(String flowId,String pointId,Integer revision) {
        var history=store.flows().stream().filter(f->f.definition().flowId().equals(flowId) && f.definition().testPoints().stream().anyMatch(p->p.id().equals(pointId)))
                .sorted(Comparator.comparingInt((FlowRevision f)->f.definition().revision()).reversed()).toList();
        require(!history.isEmpty(),"用例不存在");
        var current=revision==null?history.getFirst():history.stream().filter(f->f.definition().revision()==revision).findFirst().orElseThrow(()->new IllegalArgumentException("用例版本不存在"));
        var point=point(current,pointId);var warnings=new ArrayList<String>();List<RepositoryCatalogClient.SourceEvidence> sources=List.of();
        if(point.generatedFrom()!=null && point.generatedFrom().taskId()!=null) try {
            sources=generation.intent(point.generatedFrom().taskId(),point.generatedFrom().intentId()).sources();
        } catch(IllegalArgumentException e) {warnings.add("原生成任务不可用；用例中已保存的预期与来源引用仍保留");}
        var snapshots=scenarios.findTop500ByFlowIdAndTestPointIdOrderByCreatedAtDesc(flowId,pointId);
        var executions=snapshots.stream().map(s->new Execution(s.id,s.flowRevision,s.irHash,s.createdAt,runFor(List.of(s)))).toList();
        return new Detail(current,point,history.stream().map(f->new Version(f.definition().revision(),f.status(),CaseLibraryPolicy.contentHash(point(f,pointId)),f.confirmedAt())).toList(),executions,sources,warnings);
    }
    public Preview preview(String taskId) {
        var task=generation.get(taskId);var target=latest(task.flowId());
        var applied=task.candidates().isEmpty()?new CaseGenerationService.ApplyResult(task.flowId(),task.flowRevision(),task.flowHash(),List.of(),List.of()):generation.apply(taskId,new CaseGenerationService.ApplyRequest(task.candidates().stream().map(CaseGenerationService.CandidateView::intentId).toList(),Map.of(),null));
        var byIntent=new HashMap<String,TestPoint>();applied.points().forEach(p->byIntent.put(p.generatedFrom().intentId(),p));
        return new Preview(target.definition().revision(),target.hash(),CaseLibraryPolicy.templateHash(target.definition()).equals(CaseLibraryPolicy.templateHash(store.flow(task.flowId(),task.flowRevision()).definition())),
                task.candidates().stream().map(c->{if("REJECTED".equals(c.status()))return new Comparison(c.intentId(),"REJECTED",null,null);var match=CaseLibraryPolicy.match(target.definition(),byIntent.getOrDefault(c.intentId(),c.point()));return new Comparison(c.intentId(),match.action(),match.pointId(),match.title());}).toList());
    }
    public Adopted adopt(String taskId,Adopt request) {
        require(request!=null && request.intentIds()!=null && !request.intentIds().isEmpty(),"请选择要采纳的用例");
        var task=generation.get(taskId);var target=latest(task.flowId());
        if(target.definition().revision()!=request.targetRevision() || !target.hash().equals(request.expectedHash()))throw new RunSubmissionStore.Conflict("用例库已有新版本，请刷新建议后重新采纳");
        require(CaseLibraryPolicy.templateHash(target.definition()).equals(CaseLibraryPolicy.templateHash(store.flow(task.flowId(),task.flowRevision()).definition())),"业务流程已变更，请基于当前版本重新生成用例");
        for(String id:request.intentIds()) {
            var c=task.candidates().stream().filter(x->x.intentId().equals(id)).findFirst().orElseThrow(()->new IllegalArgumentException("候选不存在"));
            boolean ready="READY_FOR_REVIEW".equals(c.status());
            if(!ready && c.flags().contains("CONTRADICTED") && request.decisions()!=null && "DEFECT".equals(request.decisions().get(id))) {
                var detail=generation.intent(taskId,id);
                var draft=detail.rounds().stream().filter(r->r.candidate()!=null).reduce((a,b)->b).orElseThrow().candidate();
                // A human may keep a valid oracle after observing a defect, but cannot bypass missing evidence or invalid inputs.
                ready="READY_FOR_REVIEW".equals(io.yuan.octopus.scenario.generation.CandidateStatusRule.of(detail.intent(),draft,null).status());
            }
            require(ready,"候选尚有待处理问题，请补充后再采纳："+c.title());
        }
        var result=generation.apply(taskId,new CaseGenerationService.ApplyRequest(request.intentIds(),request.decisions(),null));
        var points=new ArrayList<>(target.definition().testPoints());var selected=new ArrayList<String>();int added=0,updated=0,skipped=result.skipped().size();
        for(var candidate:result.points()) {
            var match=CaseLibraryPolicy.match(target.definition().withCalls(target.definition().nodes(),points),candidate);
            require(!"CONFLICT".equals(match.action()),match.title());
            if("DUPLICATE".equals(match.action())){skipped++;continue;}
            if("UPDATE".equals(match.action())) {points.removeIf(p->p.id().equals(match.pointId()));candidate=CaseLibraryPolicy.withId(candidate,match.pointId());updated++;}
            else added++;
            points.add(candidate);selected.add(candidate.id());
        }
        if(added+updated==0)return new Adopted(target,0,0,skipped,List.of());
        require(points.size()<=100,"每个业务流程最多保存 100 个用例，请拆分业务流程");
        var draft=target.definition().withCalls(target.definition().nodes(),points);planner.validateDraft(draft);
        return new Adopted(store.saveDraft(draft),added,updated,skipped,selected);
    }
    public List<Suggestion> suggestions() {
        var latest=latestFlows();var result=new ArrayList<Suggestion>();
        for(var s:generation.recent(null)) {
            var f=latest.get(s.flowId());if(f==null)continue;
            var task=generation.get(s.id());int duplicates=0;int rejected=(int)task.candidates().stream().filter(c->"REJECTED".equals(c.status())).count();
            if(Set.of("READY","NEEDS_INPUT").contains(s.state()))duplicates=(int)preview(s.id()).items().stream().filter(m->"DUPLICATE".equals(m.action())).count();
            result.add(new Suggestion(s.id(),s.flowId(),s.flowRevision(),f.definition().name(),s.state(),task.candidates().size()-duplicates-rejected,duplicates,s.createdAt()));
        }
        return result;
    }
    private Map<String,FlowRevision> latestFlows() {
        var result=new LinkedHashMap<String,FlowRevision>();
        store.flows().forEach(f->result.merge(f.definition().flowId(),f,(a,b)->a.definition().revision()>=b.definition().revision()?a:b));return result;
    }
    private FlowRevision latest(String id){var f=latestFlows().get(id);require(f!=null,"业务流程不存在");return f;}
    private LatestRun runFor(List<BusinessTestScenario> snapshots) {
        if(snapshots.isEmpty())return null;
        var result=runs.findTop200ByScenarioIdInOrderByCreatedAtDesc(snapshots.stream().map(s->s.id).toList());if(result.isEmpty())return null;
        var r=result.getFirst();var s=snapshots.stream().filter(x->x.id.equals(r.scenarioId)).findFirst().orElseThrow();return new LatestRun(r.id,r.state,r.verdict,s.flowRevision,r.createdAt);
    }
    private static TestPoint point(FlowRevision f,String id){return f.definition().testPoints().stream().filter(p->p.id().equals(id)).findFirst().orElseThrow();}
    private static boolean blank(String s){return s==null||s.isBlank();}
}
