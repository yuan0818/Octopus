package io.yuan.octopus.scenario.testing;

import java.util.*;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import io.yuan.octopus.infra.common.SourceExploration;
import static io.yuan.octopus.scenario.testing.AgentWorkspaceModel.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Reuses source investigation and case compilation; no business request is sent by assessment or gap filling. */
@Service
public class PrecisionTestWorkflow {
    private final BusinessKnowledgeStore knowledge;
    private final ApiTestPlanningService planning;
    private final DesignedCaseCompiler compiler;
    private final RepositoryCatalogClient catalog;
    private final ApiDocumentationService documentation;
    private final ScenarioPlanner validator;
    private final ProjectContextService contexts;
    public PrecisionTestWorkflow(BusinessKnowledgeStore knowledge,ApiTestPlanningService planning,DesignedCaseCompiler compiler,
                                 RepositoryCatalogClient catalog,ApiDocumentationService documentation,ScenarioPlanner validator,ProjectContextService contexts) {
        this.knowledge=knowledge;this.planning=planning;this.compiler=compiler;this.catalog=catalog;this.documentation=documentation;this.validator=validator;this.contexts=contexts;
    }
    static boolean enabled(Turn turn){return turn.skill!=null && turn.skill.execution().workflow().contains("ASSESS_TEST_COVERAGE");}
    static Artifact artifact(Session session,Turn turn,String kind) {
        var ids=turn.tasks.stream().map(t->t.id).toList();
        return session.artifacts.stream().filter(a->ids.contains(a.id()) && kind.equals(a.kind())).reduce((a,b)->b).orElseThrow(()->new IllegalArgumentException("精准测试缺少前置产物："+kind));
    }
    static BusinessTestImpactBridge.Impact impact(Session s,Turn t){return read(artifact(s,t,"IMPACT").data(),BusinessTestImpactBridge.Impact.class);}
    static String goal(Session s,Turn turn) {
        var impact=impact(s,turn);var routes=PrecisionTestAssessment.affectedRoutes(impact);
        return turn.goal+"\n精准测试：比较基线 "+turn.context.baseCommitId()+" 与目标 "+turn.context.repository().commitId()+
                "。围绕变更行为设计输入条件、响应分支、具体 property 断言及副作用预期；探索变更文件以及其注册、路由、配置和非入口影响。\n候选接口："+String.join("，",routes.stream().limit(60).toList())+
                "\n需要调查的变更文件："+PrecisionTestAssessment.changedFiles(impact).stream().map(f->Objects.toString(f.get("path"))).limit(80).toList()+
                "\n不执行请求。已有用例仅调用接口或检查 HTTP 200 不代表覆盖了变更；不能以新响应反填预期。证据不足保留范围缺口。";
    }
    AgentWorkspaceTools.Result assess(Session s,Turn turn,Task task,Consumer<Artifact> progress) {
        var impact=impact(s,turn);var scope=turn.context.repository();
        var previous=s.artifacts.stream().filter(a->a.id().equals(task.id)).findFirst().map(a->GSON.toJsonTree(a.data()).getAsJsonObject()).orElse(null);
        ApiTestPlanningService.Result checkpoint=previous!=null && previous.has("design")?read(previous.get("design"),ApiTestPlanningService.Result.class):null;
        var context=new LinkedHashMap<String,Object>();context.put("structuredCaseDesign",true);
        context.put("precisionTesting",Map.of("baseCommitId",turn.context.baseCommitId(),"targetCommitId",scope.commitId(),"impact",Map.of("coverage",Objects.toString(impact.codeImpact().get("coverage"),"UNKNOWN"),"changedFiles",PrecisionTestAssessment.changedFiles(impact).stream().limit(200).toList(),"affectedRoutes",PrecisionTestAssessment.affectedRoutes(impact).stream().limit(100).toList(),"candidateCount",impact.testPoints().size()),
                "instruction","逐文件调查条件变化、DTO/校验/异常/过滤器/配置影响；通过读取固定版本源码与已有工具证明适用范围。测试项引用直接依据，不以接口被调用或宽泛存在性作为业务覆盖。无法定位的影响明确列为缺口。"));
        context.put("existingTests",knowledge.flows().stream().filter(f->"CONFIRMED".equals(f.status())).flatMap(f->f.definition().testPoints().stream().map(p->Map.of("flowId",f.definition().flowId(),"revision",f.definition().revision(),"pointId",p.id(),"title",p.title(),"assertions",p.assertions().values().stream().flatMap(List::stream).limit(12).toList()))).limit(200).toList());
        var backgrounds=new ArrayList<Map<String,Object>>();backgrounds.add(contexts.modelContext(scope.repositoryKey(),"",turn.context.environment()));
        for(String module:scope.modulePaths()==null?List.<String>of():scope.modulePaths())backgrounds.add(contexts.modelContext(scope.repositoryKey(),module,turn.context.environment()));
        context.put("configuredContexts",backgrounds);
        var doc=GSON.toJsonTree(artifact(s,turn,"API_DOCUMENTATION").data()).getAsJsonObject();
        if(doc.has("digest")) {var exploration=documentation.document(doc.get("digest").getAsString()).exploration();if(exploration!=null)context.put("apiDocumentationExploration",exploration);}
        if(previous!=null && previous.has("baselineComparison"))context.put("baselineComparison",read(previous.get("baselineComparison"),Object.class));
        if(checkpoint==null) {
            var sources=new ArrayList<RepositoryCatalogClient.SourceEvidence>();var reads=new ArrayList<ApiTestPlanningService.ReadEvent>();var comparison=new ArrayList<Object>();
            for(var file:PrecisionTestAssessment.changedFiles(impact).stream().limit(12).toList())for(boolean base:List.of(true,false)) {
                if(base && "ADD".equals(file.get("changeType")) || !base && "DELETE".equals(file.get("changeType")))continue;
                String path=Objects.toString(base?file.getOrDefault("oldPath",file.get("path")):file.get("path"),Objects.toString(file.get("path"),""));
                var version=new RepositoryPlanningContext.Scope(scope.repositoryKey(),scope.modulePaths(),scope.branch(),base?turn.context.baseCommitId():scope.commitId());
                int from=1;Object ranges=file.get(base?"oldRanges":"ranges");
                if(ranges instanceof List<?> list && !list.isEmpty() && list.getFirst() instanceof List<?> range && !range.isEmpty())from=Math.max(1,((Number)range.getFirst()).intValue()-15);
                try {
                    var options=new SourceExploration.Options(path,null,null,null,null,null,null,null,null,from,from+159);
                    var result=catalog.explore(version,"file",options,RepositoryCatalogClient.FileRead.class);
                    require(result.evidence()!=null && version.commitId().equals(result.evidence().commitId()),"源码版本不一致");
                    var feedback=new LinkedHashMap<String,Object>();feedback.put("evidenceId",result.evidence().id());
                    if(result.file()!=null){feedback.put("warnings",result.file().warnings());feedback.put("nextLine",result.file().nextLine());}
                    if(base)comparison.add(Map.of("comparisonOnly",true,"source",result.evidence(),"feedback",feedback));
                    else {sources.add(result.evidence());reads.add(new ApiTestPlanningService.ReadEvent("READ_FILE",List.of(path),1,options,feedback));}
                }catch(RuntimeException error) {comparison.add(Map.of("path",path,"commitId",version.commitId(),"issue",SourceToolIssue.describe(error,path)));}
            }
            context.put("baselineComparison",comparison);
            checkpoint=new ApiTestPlanningService.Result("ANALYZING","变更上下文",scope,List.of(),List.of(),sources,reads);
        }
        var design=planning.generate(scope,goal(s,turn),turn.context.model(),turn.documents,context,checkpoint,
                update->progress.accept(output(task,"PRECISION_COVERAGE","变更测试覆盖评估",Map.of("state","ANALYZING","design",update,"baselineComparison",context.getOrDefault("baselineComparison",List.of())))));
        if("PAUSED".equals(design.state()) || "ANALYZING".equals(design.state()))
            return new AgentWorkspaceTools.Result(false,false,null,"已保存源码调查进展，继续评估变更覆盖",output(task,"PRECISION_COVERAGE","变更测试覆盖评估",Map.of("state","ANALYZING","design",design,"baselineComparison",context.getOrDefault("baselineComparison",List.of()))),null);
        var operations=new LinkedHashMap<String,Operation>();knowledge.operations().forEach(o->operations.put(o.ref(),o));
        // READ_API creates the same immutable operation revisions used by compilation.
        var compilable=new ApiTestPlanningService.Result(design.state(),design.reply(),design.scope(),design.testItems().stream().filter(i->i.execution()!=null && i.blockingGaps().isEmpty()).toList(),design.questions(),design.sources(),design.reads());
        for(var candidate:compiler.compile(compilable,turn.context.model()))candidate.operations().forEach(o->operations.put(o.ref(),o));
        var report=PrecisionTestAssessment.evaluate(scope,turn.context.baseCommitId(),impact,design,knowledge.flows(),operations,(List<Map<String,Object>>)context.getOrDefault("baselineComparison",List.of()));
        return new AgentWorkspaceTools.Result(true,false,null,"已评估 "+report.requirements().size()+" 项行为要求；接口关联、属性预期和未判定范围分别保留",output(task,"PRECISION_COVERAGE","变更测试覆盖评估",report),null);
    }
    AgentWorkspaceTools.Result fill(Session s,Turn turn,Task task) {
        var report=read(artifact(s,turn,"PRECISION_COVERAGE").data(),PrecisionTestAssessment.Report.class);
        var gaps=report.requirements().stream().filter(r->"GAP".equals(r.state())).map(PrecisionTestAssessment.Requirement::id).collect(java.util.stream.Collectors.toSet());
        var previous=s.artifacts.stream().filter(a->a.id().equals(task.id)).findFirst();
        List<OrderedFlowPlanningService.Candidate> candidates;
        if(previous.isPresent() && GSON.toJsonTree(previous.get().data()).getAsJsonObject().has("drafts"))
            candidates=Arrays.asList(read(GSON.toJsonTree(previous.get().data()).getAsJsonObject().get("drafts"),OrderedFlowPlanningService.Candidate[].class));
        else {
            var design=report.design();var subset=new ApiTestPlanningService.Result(design.state(),design.reply(),design.scope(),design.testItems().stream().filter(i->gaps.contains(i.id())).toList(),design.questions(),design.sources(),design.reads());
            candidates=(subset.testItems().isEmpty()?List.<OrderedFlowPlanningService.Candidate>of():compiler.compile(subset,turn.context.model())).stream().map(c->stable(c,turn.id)).toList();
        }
        var accepted=new ArrayList<FlowRevision>();var rows=new ArrayList<Map<String,Object>>();boolean waiting=false;
        for(var candidate:candidates) {
            var original=candidate.flow();var applied=s.appliedCases.get(original.flowId());FlowRevision confirmed=null;
            if(applied!=null) {
                var saved=knowledge.flows().stream().filter(f->f.definition().flowId().equals(applied.definition().flowId()) && "CONFIRMED".equals(f.status()))
                        .max(Comparator.comparingInt(f->f.definition().revision())).orElseGet(()->knowledge.flow(applied.definition().flowId(),applied.definition().revision()));
                if("CONFIRMED".equals(saved.status())) {verifyAdoption(original,saved.definition());confirmed=saved;accepted.add(saved);}
            }
            var inspection=validator.inspect(confirmed==null?original:confirmed.definition());
            boolean ready=confirmed!=null && inspection.valid();waiting|=!ready;
            var row=new LinkedHashMap<String,Object>();row.put("flowId",original.flowId());row.put("flowRevision",confirmed==null?null:confirmed.definition().revision());row.put("title",original.name());row.put("state",ready?"CONFIRMED":inspection.valid()?"REVIEWABLE":"NEEDS_INPUT");
            row.put("designItemId",original.testPoints().getFirst().design().designItemId());row.put("issues",inspection.issues());row.put("questions",candidate.plan().questions());row.put("preconditions",original.testPoints().getFirst().design().preconditions());rows.add(row);
        }
        var data=new LinkedHashMap<String,Object>();data.put("format","PRECISION_PLAN");data.put("state",waiting?"AWAITING_REVIEW":"READY");data.put("report",report);data.put("drafts",candidates);data.put("cases",rows);data.put("accepted",accepted);data.put("executed",false);
        data.put("total",rows.size());data.put("reviewable",rows.stream().filter(r->!"NEEDS_INPUT".equals(r.get("state"))).count());
        return new AgentWorkspaceTools.Result(true,waiting,null,waiting?"缺口用例已生成。请审阅、保存并确认用例后继续精准测试；尚未发送业务请求":"已有覆盖与已确认的补充用例已准备完成，等待确认执行范围",output(task,"PRECISION_PLAN","精准测试选例与缺口用例",data),null,candidates);
    }
    PrecisionSelection freeze(Session s,Turn turn) {
        var report=read(artifact(s,turn,"PRECISION_COVERAGE").data(),PrecisionTestAssessment.Report.class);
        var plan=GSON.toJsonTree(artifact(s,turn,"PRECISION_PLAN").data()).getAsJsonObject();
        require("READY".equals(plan.get("state").getAsString()),"请先审阅并确认补充用例");
        var points=new LinkedHashMap<String,BusinessTestImpactBridge.AffectedPoint>();
        var hashes=new TreeMap<String,String>();var satisfied=new HashSet<String>();var supplemented=new HashMap<String,List<String>>();
        for(var decision:report.decisions())if(decision.selected()) {
            var revision=knowledge.flow(decision.flowId(),decision.revision());
            require("CONFIRMED".equals(revision.status()),"所选用例不再是已确认版本，请重新评估");
            var f=revision.definition();var point=f.testPoints().stream().filter(p->p.id().equals(decision.pointId())).findFirst().orElseThrow();
            var calls=f.steps()==null?f.nodes():OrderedFlows.prefix(f,point).stream().flatMap(g->g.calls().stream()).toList();
            points.put(decision.key(),new BusinessTestImpactBridge.AffectedPoint(f.flowId(),f.revision(),point.id(),calls.stream().map(FlowNode::id).toList(),List.of(),List.of("selection-"+hash(decision).substring(0,24)),decision.reason()));
            hashes.put(f.flowId()+"@"+f.revision(),revision.hash());satisfied.addAll(decision.requirements());
        }
        for(var accepted:read(plan.get("accepted"),FlowRevision[].class)) {
            var revision=knowledge.flow(accepted.definition().flowId(),accepted.definition().revision());
            require("CONFIRMED".equals(revision.status()) && accepted.hash().equals(revision.hash()),"补充用例版本已变化，请重新审阅");
            var f=revision.definition();hashes.put(f.flowId()+"@"+f.revision(),revision.hash());
            for(var point:f.testPoints()) {
                satisfied.add(point.design().designItemId());
                supplemented.computeIfAbsent(point.design().designItemId(),id->new ArrayList<>()).add(f.flowId()+"@"+f.revision()+"#"+point.id());
                var p=new BusinessTestImpactBridge.AffectedPoint(f.flowId(),f.revision(),point.id(),point.covers(),List.of(),List.of("design-"+hash(point.design()).substring(0,24)),"补充源码设计缺口："+point.design().designItemId()+"；完整保留已确认用例的前置与清理步骤");
                points.put(PrecisionTestAssessment.key(p),p);
            }
        }
        var missing=report.requirements().stream().filter(r->!satisfied.contains(r.id())).map(PrecisionTestAssessment.Requirement::id).toList();
        var assessment=new LinkedHashMap<String,Object>();assessment.put("reportDigest",report.digest());assessment.put("requirements",report.requirements().stream().map(r->supplemented.containsKey(r.id())?new PrecisionTestAssessment.Requirement(r.id(),r.title(),r.category(),"SUPPLEMENTED",r.operations(),r.properties(),supplemented.get(r.id()),r.evidenceIds(),r.gaps()):r).toList());
        assessment.put("remainingRequirements",missing);assessment.put("unknowns",report.unknowns());assessment.put("changes",report.changes());assessment.put("decisions",report.decisions());
        assessment.put("runtimeCodeCoverage","NOT_COLLECTED");assessment.put("complete",missing.isEmpty() && report.unknowns().isEmpty() && !report.requirements().isEmpty());
        var code=new LinkedHashMap<>(report.impact().codeImpact());code.put("selectionEvidenceKind","STATIC_TEST_DESIGN_AND_IMPACT");
        var raw=new BusinessTestImpactBridge.Impact(code,List.copyOf(points.values()),report.impact().unmappedEndpoints());
        String evidenceDigest=knowledge.saveImpact(raw);
        var frozenImpact=new BusinessTestImpactBridge.Impact(code,raw.testPoints().stream().map(p->new BusinessTestImpactBridge.AffectedPoint(p.flowId(),p.flowRevision(),p.testPointId(),p.affectedNodes(),p.prerequisiteNodes(),p.evidenceRefs().stream().map(id->evidenceDigest+":"+id).toList(),p.reason())).toList(),raw.unmappedEndpoints());
        var request=turn.tasks.stream().filter(t->t.plan.action()==Action.ANALYZE_IMPACT).findFirst().orElseThrow().regressionRequest;
        return PrecisionSelection.create(request,frozenImpact,hashes,assessment);
    }
    static void verifyAdoption(Flow original,Flow confirmed) {
        require(original.flowId().equals(confirmed.flowId()) && original.testPoints().size()==confirmed.testPoints().size(),"补充用例的身份或测试点已变化，请重新评估");
        for(var point:original.testPoints()) {
            var saved=confirmed.testPoints().stream().filter(p->p.id().equals(point.id())).findFirst().orElseThrow();
            require(canonical(point.design()).equals(canonical(saved.design())),"补充用例的源码设计依据已变化，请重新评估");
        }
        CaseDesign.validateTrace(confirmed);
        if(original.cleanup()!=null)require(canonical(original.cleanup()).equals(canonical(confirmed.cleanup())),"补充用例的清理步骤已变化，请重新评估");
        for(var node:original.nodes()) {
            var actual=confirmed.nodes().stream().filter(n->n.id().equals(node.id())).findFirst().orElseThrow();
            require(canonical(node.outputs()).equals(canonical(actual.outputs())),"补充用例的输出与数据传递已变化，请重新评估");
            for(var point:confirmed.testPoints()) {
                var inputs=new HashSet<>(actual.inputs().keySet());inputs.addAll(point.inputOverrides().getOrDefault(actual.id(),Map.of()).keySet());
                require(inputs.equals(node.inputs().keySet()),"补充用例增加了设计外输入条件，请重新评估");
            }
        }
    }
    private static OrderedFlowPlanningService.Candidate stable(OrderedFlowPlanningService.Candidate c,String turn) {
        var f=c.flow();String id="precision_"+hash(List.of(turn,f.testPoints().getFirst().design())).substring(0,32);
        var flow=new Flow(id,0,f.name(),f.initialContext(),f.nodes(),f.dependencies(),f.stateModels(),f.testPoints(),f.steps(),f.cleanup());
        return new OrderedFlowPlanningService.Candidate(flow,c.plan(),c.model(),c.searchedOperationRefs(),c.catalogHash(),c.operations(),c.repository());
    }
    static Artifact output(Task task,String kind,String title,Object data){return new Artifact(task.id,kind,title,data,java.time.Instant.now().toString());}
}
