package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.canonical;
import java.util.*;

/** Preserve human bindings and oracles by call identity. Structural deletions are explicit reviewable changes. */
public final class AgentFlowEvolution {
    private AgentFlowEvolution() {}
    public static Flow apply(Flow base,Flow generated,OrderedFlowPlanningService.Plan plan) {
        var old=new LinkedHashMap<String,FlowNode>();base.nodes().forEach(n->old.put(n.id(),n));
        var retained=new HashSet<String>();var groups=new ArrayList<FlowStep>();
        for(int i=0;i<plan.steps().size();i++) {
            var step=plan.steps().get(i);var fresh=generated.steps().get(i);
            require(step.existingCallIds()!=null && step.existingCallIds().size()==fresh.calls().size(),"演进计划必须逐调用声明 existingCallIds，新增调用填 null");
            var calls=new ArrayList<FlowNode>();
            for(int j=0;j<fresh.calls().size();j++) {
                var n=fresh.calls().get(j);var id=step.existingCallIds().get(j);
                if(id==null || id.isBlank()) calls.add(new FlowNode("call_"+UUID.randomUUID().toString().replace("-",""),n.label(),n.operationRef(),n.inputs(),n.outputs(),n.states(),n.waitMillis()));
                else {
                    var before=old.get(id);require(before!=null && retained.add(id),"已有调用 ID 不存在或被重复使用");
                    calls.add(new FlowNode(id,before.label(),n.operationRef(),before.inputs(),before.outputs(),before.states(),before.waitMillis(),before.preparation(),before.poll()));
                }
            }
            groups.add(new FlowStep(step.id(),step.label(),step.mode(),calls));
        }
        restoreGroupAssertions(base,groups);
        var ids=groups.stream().flatMap(s->s.calls().stream()).map(FlowNode::id).toList();
        var points=base.testPoints().stream().map(p->{
            var assertions=new LinkedHashMap<String,List<Assertion>>();p.assertions().forEach((id,a)->{if(retained.contains(id))assertions.put(id,a);});
            var overrides=new LinkedHashMap<String,Map<String,Binding>>();p.inputOverrides().forEach((id,a)->{if(retained.contains(id))overrides.put(id,a);});
            boolean full=p.covers().containsAll(old.keySet()) && p.endAtStepRef()==null;
            // An invalid end marker is retained for the validator to flag; never silently broaden a partial test.
            return new TestPoint(p.id(),p.title(),full?ids:p.covers().stream().filter(retained::contains).toList(),assertions,overrides,p.intentionallyViolatedRule(),p.endAtStepRef(),
                    p.suppressedOutputCalls()==null?null:p.suppressedOutputCalls().stream().filter(retained::contains).toList(),p.generatedFrom());
        }).toList();
        require(!groups.isEmpty(),"已有链路不能被空规划覆盖，请明确缺失接口或补充版本分析");
        return new Flow(base.flowId(),base.revision(),generated.name(),base.initialContext(),null,List.of(),base.stateModels(),points,groups,base.cleanup());
    }
    /** Group IDs may change; keep each oracle after its original calls and required outputs. */
    private static void restoreGroupAssertions(Flow base,List<FlowStep> groups) {
        var callGroups=new HashMap<String,Integer>();
        var outputGroups=new HashMap<String,Integer>();
        var stepGroups=new HashMap<String,Integer>();
        base.initialContext().keySet().forEach(key->outputGroups.put(key,-1));
        for(int i=0;i<groups.size();i++) {
            int index=i;var group=groups.get(i);stepGroups.put(group.id(),i);
            group.calls().forEach(call->{
                callGroups.put(call.id(),index);
                call.outputs().forEach(output->outputGroups.put(output.key(),index));
            });
        }
        for(int i=0;i<base.steps().size();i++) {
            var before=base.steps().get(i);
            int boundary=before.calls().stream().mapToInt(call->callGroups.getOrDefault(call.id(),-1)).max().orElse(-1);
            for(var assertion:before.assertions()) {
                String failure="无法保留步骤断言 "+before.id()+"/"+assertion.id()+"：";
                require(boundary>=0,failure+"原步骤的调用已全部删除，请先人工调整断言");
                require(outputGroups.containsKey(assertion.leftKey()) && outputGroups.containsKey(assertion.rightKey()),
                        failure+"依赖的输出已被删除，请保留对应调用或先人工调整断言");
                int target=Math.max(boundary,Math.max(outputGroups.get(assertion.leftKey()),outputGroups.get(assertion.rightKey())));
                for(var point:base.testPoints()) {
                    if(point.endAtStepRef()==null)continue;
                    int oldEnd=-1;
                    for(int j=0;j<base.steps().size();j++)if(base.steps().get(j).id().equals(point.endAtStepRef()))oldEnd=j;
                    Integer newEnd=stepGroups.get(point.endAtStepRef());
                    require(oldEnd>=0 && newEnd!=null && (i<=oldEnd)==(target<=newEnd),
                            failure+"用例 "+point.id()+" 的执行范围发生变化，请先人工调整终止步骤");
                }
                var group=groups.get(target);
                require(group.assertions().stream().noneMatch(a->a.id().equals(assertion.id())),
                        failure+"合并后的步骤存在同名断言，请先人工重命名");
                var assertions=new ArrayList<>(group.assertions());assertions.add(assertion);
                groups.set(target,new FlowStep(group.id(),group.label(),group.mode(),group.calls(),assertions));
            }
        }
    }
    public static List<String> changes(Flow before,Flow after) {
        var result=new ArrayList<String>();
        if(before==null) {result.add("新建业务流程，共 "+after.nodes().size()+" 个接口调用");return result;}
        var old=new LinkedHashMap<String,FlowNode>();before.nodes().forEach(n->old.put(n.id(),n));
        var next=new LinkedHashMap<String,FlowNode>();after.nodes().forEach(n->next.put(n.id(),n));
        after.nodes().forEach(n->{var prior=old.get(n.id());if(prior==null)result.add("新增："+n.label());
            else if(!prior.operationRef().equals(n.operationRef()))result.add("更新契约版本："+n.label()+"；保留原参数和断言，需检查兼容性");
            else if(!canonical(prior).equals(canonical(n)))result.add("调整配置："+n.label());});
        before.nodes().stream().filter(n->!next.containsKey(n.id())).forEach(n->result.add("删除："+n.label()+"，同时移除该调用的测试覆盖、断言和参数覆盖"));
        if(!before.nodes().stream().map(FlowNode::id).toList().equals(after.nodes().stream().map(FlowNode::id).toList()))result.add("调用顺序或链路结构已变化，请检查上下游数据依赖与收尾步骤");
        if(!canonical(before.steps()).equals(canonical(after.steps())))result.add("步骤分组、执行模式或步骤断言已变化，请审阅串并行关系");
        if(!canonical(before.testPoints()).equals(canonical(after.testPoints())))result.add("测试点配置已变化，请检查差异中的断言和覆盖范围");
        if(result.isEmpty())result.add("链路保持不变");return result;
    }
}
