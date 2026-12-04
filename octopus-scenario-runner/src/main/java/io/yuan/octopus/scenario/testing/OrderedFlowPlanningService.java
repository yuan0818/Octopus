package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@Service
public class OrderedFlowPlanningService {
    public record Message(String role,String content) {}
    public record Request(String goal,List<String> operationRefs,String model,List<Message> history,
                          List<PlanningDocuments.Document> documents,Plan previousPlan,RepositoryPlanningContext.Scope scope) {
        public Request(String goal,List<String> operationRefs,String model) { this(goal,operationRefs,model,null,null,null,null); }
        public Request(String goal,List<String> operationRefs,String model,List<Message> history,List<PlanningDocuments.Document> documents,Plan previousPlan) { this(goal,operationRefs,model,history,documents,previousPlan,null); }
    }
    public record PlannedStep(String id,String label,String mode,List<String> operationRefs,String reason,List<String> existingCallIds) {
        public PlannedStep(String id,String label,String mode,List<String> operationRefs,String reason) { this(id,label,mode,operationRefs,reason,null); }
    }
    public record Plan(String name,List<PlannedStep> steps,List<String> assumptions,List<String> questions,String reply) {
        public Plan(String name,List<PlannedStep> steps,List<String> assumptions,List<String> questions) { this(name,steps,assumptions,questions,null); }
    }
    public record Candidate(Flow flow,Plan plan,String model,List<String> searchedOperationRefs,String catalogHash,
                            List<Operation> operations,RepositoryPlanningContext.Summary repository) {}
    private final BusinessKnowledgeStore store;
    private final FlowModelClient client;
    private final RepositoryPlanningContext repositories;
    @org.springframework.beans.factory.annotation.Autowired
    public OrderedFlowPlanningService(BusinessKnowledgeStore store,FlowModelClient client,RepositoryPlanningContext repositories) {this.store=store;this.client=client;this.repositories=repositories;}
    OrderedFlowPlanningService(BusinessKnowledgeStore store,FlowModelClient client) {this(store,client,null);}
    public Candidate generate(Request request) {
        return generate(request,null,List.of());
    }
    public Candidate generate(Request request,Flow baseline,List<AgentWorkspaceModel.Memory> memories) {
        return generate(request,baseline,memories,null);
    }
    public Candidate generate(Request request,Flow baseline,List<AgentWorkspaceModel.Memory> memories,Object testDesign) {
        require(request.goal()!=null && !request.goal().isBlank() && request.goal().length()<=12000,"请填写业务目标，最多 12000 字");
        require(request.operationRefs()!=null && request.operationRefs().size()<=300 && request.operationRefs().stream().allMatch(r->r!=null && !r.isBlank()),"最多选择 300 个候选 API 版本");
        var history=request.history()==null?List.<Message>of():request.history();
        require(history.size()<=24 && history.stream().allMatch(m->m!=null && m.role()!=null && Set.of("user","assistant").contains(m.role())
                && m.content()!=null && !m.content().isBlank() && m.content().length()<=12000),"对话历史无效，最多保留 24 条消息，每条最多 12000 字");
        require(history.stream().mapToInt(m->m.content().length()).sum()<=48000,"对话历史过长，请开始新对话");
        var documents=PlanningDocuments.validate(request.documents());
        if(request.previousPlan()!=null) require(GSON.toJson(request.previousPlan()).length()<=200000,"上一版草稿超过大小限制");
        require(request.scope()==null || request.operationRefs().isEmpty(),"仓库规划由服务端发现接口，不能同时指定候选 API");
        var previousRefs=request.previousPlan()==null || request.previousPlan().steps()==null ? Set.<String>of()
                : request.previousPlan().steps().stream().filter(Objects::nonNull).filter(s->s.operationRefs()!=null).flatMap(s->s.operationRefs().stream()).collect(java.util.stream.Collectors.toSet());
        var search=request.goal()+"\n"+history.stream().map(Message::content).collect(java.util.stream.Collectors.joining("\n"))
                +"\n"+documents.stream().map(PlanningDocuments.Document::content).collect(java.util.stream.Collectors.joining("\n"));
        var repository=request.scope()==null?null:repositories.resolve(request.scope(),search,previousRefs);
        var operations=repository==null?request.operationRefs().stream().distinct().map(store::operation).toList():repository.operations();
        var byRef=new LinkedHashMap<String,Operation>();operations.forEach(o->byRef.put(o.ref(),o));
        var facts=operations.stream().map(o->Map.<String,Object>of("ref",o.ref(),"method",o.method(),"path",o.path(),
                "inputs",o.inputs(),"requestSchema",o.requestSchema()==null?Map.of():o.requestSchema(),
                "responseSchema",o.responseSchema()==null?Map.of():o.responseSchema(),"source",o.source(),"module",o.service(),"implementations",o.implementations())).toList();
        Map<String,Object> context=new LinkedHashMap<>();context.put("goal",request.goal());context.put("operations",facts);
        context.put("history",history);context.put("documents",documents);
        if(repository!=null) context.put("repository",repository.facts());
        if(request.previousPlan()!=null) context.put("previousPlan",request.previousPlan());
        if(baseline!=null) {
            require(baseline.steps()!=null,"请先将历史画布迁移为有序流程");
            context.put("baseline",baseline);
        }
        context.put("memories",memories);
        if(testDesign!=null)context.put("testDesign",testDesign);
        int inputBudget=io.yuan.octopus.infra.common.ModelContextLimits.inputTokens(client.inputTokenBudget(request.model()));
        if(io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context)>inputBudget) {
            // Choosing and ordering APIs needs response statuses; full field contracts stay in byRef
            // and are passed to the subsequent per-step completion stage.
            context.put("operations",facts.stream().map(fact->{
                var compact=new LinkedHashMap<>(fact);
                var schema=compact.remove("responseSchema");
                compact.put("responseStatuses",schema instanceof Map<?,?> responses?List.copyOf(responses.keySet()):List.of());
                return compact;
            }).toList());
            context.put("contractDetail","本阶段响应只提供状态码摘要；完整响应字段契约已保存，后续逐步骤补全时读取，不得根据摘要推断字段缺失。");
        }
        var ledger=new ArrayList<ApiTestPlanningService.ReadEvent>();
        var stage=new ModelStage("ORDERED_PLAN",ledger);
        while(true) {
            require(io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(context)<=inputBudget,"规划背景超过模型上下文限制，请缩小模块范围或对话内容");
            var response=stage.call(()->client.planOrdered(request.model(),context));
            Plan plan;
            try {
                plan=stage.parse(response,Plan.class);
            } catch(RuntimeException e) {
                if(!stage.repair(response,Plan.class,e,"SCHEMA",context))throw new IllegalArgumentException("流程规划格式修复次数已用完，原草稿未改变",e);
                continue;
            }
            Candidate result;
            try {
                result=materialize(plan,response.model(),byRef);
                if(baseline!=null) result=new Candidate(AgentFlowEvolution.apply(baseline,result.flow(),plan),plan,result.model(),result.searchedOperationRefs(),result.catalogHash(),List.of(),null);
            }
            catch(IllegalArgumentException e) {
                if(!stage.repair(response,Plan.class,e,"SEMANTIC",context))throw e;
                continue;
            }
            var used=result.flow().nodes().stream().map(FlowNode::operationRef).distinct().map(byRef::get).toList();
            // Register only the immutable API versions actually used by a validated candidate. Never save/execute a flow.
            if(repository!=null) used=used.stream().map(store::saveOperation).toList();
            return new Candidate(result.flow(),result.plan(),result.model(),result.searchedOperationRefs(),result.catalogHash(),used,repository==null?null:repository.summary());
        }
    }
    static Candidate materialize(Plan plan,String model,Map<String,Operation> operations) {
        require(plan!=null && plan.name()!=null && !plan.name().isBlank() && plan.name().length()<=300
                && plan.steps()!=null && plan.steps().size()<=100 && plan.assumptions()!=null && plan.questions()!=null,"流程规划结构不完整");
        for(var list:List.of(plan.assumptions(),plan.questions())) require(list.size()<=100 && list.stream().allMatch(s->s!=null && s.length()<=4000),"规划说明超过限制");
        require(plan.reply()==null || plan.reply().length()<=6000,"规划回复超过限制");
        List<FlowStep> groups=new ArrayList<>();Map<String,List<Assertion>> assertions=new LinkedHashMap<>();
        List<String> ids=new ArrayList<>();Set<String> stepIds=new HashSet<>();int count=0;
        for(var step:plan.steps()) {
            require(step!=null,"规划步骤不能为空");
            identifier(step.id(),"step id");require(stepIds.add(step.id()),"重复的步骤 ID");
            require(step.label()!=null && step.reason()!=null && !step.reason().isBlank() && step.reason().length()<=4000,"步骤缺少选择和排序依据");
            require(Set.of("SERIAL","PARALLEL").contains(step.mode()) && step.operationRefs()!=null && !step.operationRefs().isEmpty(),"步骤只能包含串行或并行调用列表");
            List<FlowNode> calls=new ArrayList<>();
            for(String ref:step.operationRefs()) {
                require(++count<=300,"流程最多 300 次 API 调用");var operation=operations.get(ref);
                require(operation!=null,"规划选择了候选范围之外的 API");
                require(!"PARALLEL".equals(step.mode()) || Set.of("GET","HEAD","OPTIONS").contains(operation.method()),"自动规划只允许独立只读查询并行，写调用须串行");
                String id=step.id()+"_call_"+calls.size();ids.add(id);
                calls.add(new FlowNode(id,operation.method()+" "+operation.path(),ref,Map.of(),List.of(),List.of(),0));
                // A declaration lists possible responses; choosing one requires this case's conditions.
                assertions.put(id,List.of());
            }
            groups.add(new FlowStep(step.id(),step.label(),step.mode(),calls));
        }
        require(!groups.isEmpty() || !plan.questions().isEmpty(),"没有可用流程时必须给出具体缺口");
        Flow flow=new Flow("flow_"+UUID.randomUUID().toString().replace("-",""),0,plan.name(),Map.of(),null,List.of(),List.of(),
                List.of(new TestPoint("normal","正常业务流程",ids,assertions,Map.of(),null)),groups);
        return new Candidate(flow,plan,model,List.copyOf(operations.keySet()),hash(operations),List.of(),null);
    }
}
