package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AgentFlowEvolutionTest {
    Flow baseline() {
        var f=TestingFixtures.flow();return new Flow(f.flowId(),3,f.name(),f.initialContext(),null,List.of(),f.stateModels(),f.testPoints(),
                List.of(new FlowStep("existing","原有步骤","SERIAL",f.nodes())),f.cleanup());
    }
    @Test void contractUpdateAndExtensionKeepManualBindingsOraclesAndStableCallIds() {
        var base=baseline();var calls=base.nodes();var generated=new Flow("temporary",0,"扩展后",Map.of(),null,List.of(),List.of(),List.of(),
                List.of(new FlowStep("existing","原有步骤","SERIAL",List.of(
                    new FlowNode("new1","generated","updated@v2",Map.of(),List.of(),List.of(),0),
                    new FlowNode("new2","generated",calls.get(1).operationRef(),Map.of(),List.of(),List.of(),0),
                    new FlowNode("new3","退款","refund@v2",Map.of(),List.of(),List.of(),0)))));
        var plan=new OrderedFlowPlanningService.Plan("扩展后",List.of(new OrderedFlowPlanningService.PlannedStep("existing","原有步骤","SERIAL",List.of("updated@v2",calls.get(1).operationRef(),"refund@v2"),"更新契约并扩展退款",Arrays.asList(calls.getFirst().id(),calls.get(1).id(),null))),List.of(),List.of());
        var result=AgentFlowEvolution.apply(base,generated,plan);
        assertEquals(base.flowId(),result.flowId());assertEquals(3,result.revision());assertEquals(calls.getFirst().id(),result.nodes().getFirst().id());
        assertEquals(calls.getFirst().inputs(),result.nodes().getFirst().inputs());assertEquals(calls.getFirst().outputs(),result.nodes().getFirst().outputs());
        assertEquals(base.testPoints().getFirst().assertions(),result.testPoints().getFirst().assertions());
        assertEquals(3,result.nodes().size());assertEquals("updated@v2",result.nodes().getFirst().operationRef());
        assertTrue(AgentFlowEvolution.changes(base,result).stream().anyMatch(c->c.startsWith("更新契约")));
    }
    @Test void missingOrDuplicateExistingIdsAreRejectedInsteadOfReplacingConfiguration() {
        var base=baseline();var step=base.steps().getFirst();
        var missing=new OrderedFlowPlanningService.PlannedStep(step.id(),step.label(),step.mode(),step.calls().stream().map(FlowNode::operationRef).toList(),"reason");
        assertThrows(IllegalArgumentException.class,()->AgentFlowEvolution.apply(base,base,new OrderedFlowPlanningService.Plan("x",List.of(missing),List.of(),List.of())));
        var duplicate=new OrderedFlowPlanningService.PlannedStep(step.id(),step.label(),step.mode(),missing.operationRefs(),"reason",Collections.nCopies(step.calls().size(),step.calls().getFirst().id()));
        assertThrows(IllegalArgumentException.class,()->AgentFlowEvolution.apply(base,base,new OrderedFlowPlanningService.Plan("x",List.of(duplicate),List.of(),List.of())));
    }

    FlowNode query(String id) {
        return new FlowNode(id,id,"query@v1",Map.of(),List.of(new Output(id+".id","$.id","string",false)),List.of(),0);
    }
    Flow comparisonFlow(List<FlowStep> steps,String end) {
        var calls=steps.stream().flatMap(s->s.calls().stream()).toList();
        var assertions=new LinkedHashMap<String,List<Assertion>>();
        calls.forEach(c->assertions.put(c.id(),List.of(new Assertion("status","STATUS_EQUALS",null,200))));
        var point=new TestPoint("normal","比较结果",calls.stream().map(FlowNode::id).toList(),assertions,Map.of(),null,end);
        return new Flow("comparison",1,"比较结果",Map.of(),null,List.of(),List.of(),List.of(point),steps);
    }
    Flow evolve(Flow base,List<FlowStep> steps) {
        var plan=new OrderedFlowPlanningService.Plan("重新分组",steps.stream().map(s->new OrderedFlowPlanningService.PlannedStep(
                s.id(),s.label(),s.mode(),s.calls().stream().map(FlowNode::operationRef).toList(),"重新分组",s.calls().stream().map(FlowNode::id).toList())).toList(),List.of(),List.of());
        var generated=new Flow("temporary",0,"重新分组",Map.of(),null,List.of(),List.of(),List.of(),steps);
        return AgentFlowEvolution.apply(base,generated,plan);
    }
    void validateExecutable(Flow flow) {
        var store=mock(BusinessKnowledgeStore.class);
        when(store.operation("query@v1")).thenReturn(new Operation("query","v1","fixture","api","GET","/query",Map.of(),Map.of(),
                Map.of("200",Map.of("type","object")),List.of(),new Source("MANUAL","fixture","v1"),List.of("http","json"),null));
        new ScenarioPlanner(store,new IrValidator(new CapabilityRegistry())).validateFlow(flow);
    }
    @Test void renamingOrSplittingGroupsPreservesExecutableComparisons() {
        var a=query("a");var b=query("b");var check=new GroupAssertion("same","a.id","b.id");
        var base=comparisonFlow(List.of(new FlowStep("old","原步骤","SERIAL",List.of(a,b),List.of(check))),null);
        var variants=List.of(List.of(new FlowStep("renamed","重命名","SERIAL",List.of(a,b))),
                List.of(new FlowStep("old","第一步","SERIAL",List.of(a)),new FlowStep("second","第二步","SERIAL",List.of(b))));
        for(var steps:variants) {
            var result=evolve(base,steps);
            assertEquals(List.of(check),result.steps().getLast().assertions());
            assertEquals(1,result.steps().stream().mapToInt(s->s.assertions().size()).sum());
            validateExecutable(result);
        }
        assertEquals(List.of(check),base.steps().getFirst().assertions(),"The source revision stays intact");
    }
    @Test void reorderedComparisonWaitsForOutputsFromOtherOriginalGroups() {
        var a=query("a");var b=query("b");var check=new GroupAssertion("same","a.id","b.id");
        var base=comparisonFlow(List.of(new FlowStep("first","第一步","SERIAL",List.of(a)),
                new FlowStep("second","第二步","SERIAL",List.of(b),List.of(check))),null);
        var result=evolve(base,List.of(new FlowStep("second","先执行 b","SERIAL",List.of(b)),new FlowStep("first","后执行 a","SERIAL",List.of(a))));
        assertTrue(result.steps().getFirst().assertions().isEmpty());
        assertEquals(List.of(check),result.steps().getLast().assertions());
        validateExecutable(result);
    }
    @Test void mergedGroupsRetainEveryComparisonAndRejectCollidingIds() {
        var a=query("a");var b=query("b");var one=new GroupAssertion("one","a.id","a.id");var two=new GroupAssertion("two","a.id","b.id");
        var first=new FlowStep("first","第一步","SERIAL",List.of(a),List.of(one));
        var base=comparisonFlow(List.of(first,new FlowStep("second","第二步","SERIAL",List.of(b),List.of(two))),null);
        var merged=List.of(new FlowStep("merged","合并步骤","SERIAL",List.of(a,b)));
        var result=evolve(base,merged);
        assertEquals(List.of(one,two),result.steps().getFirst().assertions());
        validateExecutable(result);
        var collision=comparisonFlow(List.of(first,new FlowStep("second","第二步","SERIAL",List.of(b),List.of(new GroupAssertion("one","a.id","b.id")))),null);
        assertTrue(assertThrows(IllegalArgumentException.class,()->evolve(collision,merged)).getMessage().contains("同名断言"));
    }
    @Test void deletingComparedOutputsOrTheirWholeGroupRequiresManualResolution() {
        var a=query("a");var b=query("b");var c=query("c");
        var base=comparisonFlow(List.of(new FlowStep("old","比较","SERIAL",List.of(a,b),List.of(new GroupAssertion("same","a.id","b.id"))),
                new FlowStep("later","后续","SERIAL",List.of(c))),null);
        var missingOutput=List.of(new FlowStep("old","比较","SERIAL",List.of(a)),new FlowStep("later","后续","SERIAL",List.of(c)));
        assertTrue(assertThrows(IllegalArgumentException.class,()->evolve(base,missingOutput)).getMessage().contains("依赖的输出已被删除"));
        assertTrue(assertThrows(IllegalArgumentException.class,()->evolve(base,List.of(new FlowStep("later","后续","SERIAL",List.of(c))))).getMessage().contains("调用已全部删除"));
    }
    @Test void splittingCannotMoveAnExistingComparisonOutsideAPrefixCase() {
        var a=query("a");var b=query("b");
        var base=comparisonFlow(List.of(new FlowStep("old","比较","SERIAL",List.of(a,b),List.of(new GroupAssertion("same","a.id","b.id")))),"old");
        var split=List.of(new FlowStep("old","第一步","SERIAL",List.of(a)),new FlowStep("second","第二步","SERIAL",List.of(b)));
        assertTrue(assertThrows(IllegalArgumentException.class,()->evolve(base,split)).getMessage().contains("执行范围发生变化"));
    }
}
