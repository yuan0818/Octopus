package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.springframework.stereotype.Service;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Compiles each independent design separately. No default status, model reinterpretation or business IO. */
@Service
public class DesignedCaseCompiler {
    private final RepositoryPlanningContext repositories;
    private final BusinessKnowledgeStore knowledge;
    public DesignedCaseCompiler(RepositoryPlanningContext repositories,BusinessKnowledgeStore knowledge) {this.repositories=repositories;this.knowledge=knowledge;}
    public List<OrderedFlowPlanningService.Candidate> compile(ApiTestPlanningService.Result design,String model) {
        var requested=design.testItems().stream().filter(i->i.execution()!=null).flatMap(i->i.execution().calls().stream()).map(CaseDesign.Call::operationRef).collect(java.util.stream.Collectors.toSet());
        var resolved=repositories.resolve(design.scope(),design.reply(),requested);
        var operations=new LinkedHashMap<String,Operation>();resolved.operations().forEach(o->operations.put(o.ref(),o));
        var result=new ArrayList<OrderedFlowPlanningService.Candidate>();
        var evidence=design.sources().stream().filter(s->!Set.of("UNSUPPORTED","SOURCE_INDEX").contains(s.kind())).map(RepositoryCatalogClient.SourceEvidence::id).collect(java.util.stream.Collectors.toSet());
        for(var item:design.testItems()) if(Set.of("API","INTEGRATION").contains(item.automation()) && item.execution()!=null) {
            CaseDesign.validate(item.execution(),operations.keySet(),evidence);
            var flow=materialize(item,operations,hash(design.scope()));
            var used=flow.nodes().stream().map(FlowNode::operationRef).distinct().map(operations::get).map(knowledge::saveOperation).toList();
            var plan=new OrderedFlowPlanningService.Plan(item.title(),List.of(),item.runtimeConditions(),item.blockingGaps(),"已按设计 "+item.id()+" 生成独立用例，尚未执行");
            result.add(new OrderedFlowPlanningService.Candidate(flow,plan,model,used.stream().map(Operation::ref).toList(),hash(used),used,resolved.summary()));
        }
        return List.copyOf(result);
    }
    static Flow materialize(ApiTestPlanningService.Item item,Map<String,Operation> operations,String scopeHash) {
        var steps=new ArrayList<FlowStep>();var variables=new LinkedHashMap<String,Variable>();var produced=new HashSet<String>();
        var assertions=new LinkedHashMap<String,List<Assertion>>();var statuses=new LinkedHashMap<String,Integer>();
        var sources=new LinkedHashMap<String,ExpectationSource>();
        for(var call:item.execution().calls()) {
            var op=operations.get(call.operationRef());require(op!=null,"设计 API 不存在");
            require(op.responseSchema()!=null && op.responseSchema().containsKey(call.expectedStatus().toString()),"设计响应码未在该 API 契约声明");
            var inputs=new LinkedHashMap<String,Binding>();
            for(var input:call.inputs()) {
                var port=op.inputs().get(input.port());require(port!=null,"设计输入不属于接口："+input.port());var value=CaseDesign.value(input.valueJson());
                require(!"literal".equals(input.source()) || IrValidator.matches(value,port.type()),"设计输入类型不符："+input.port());
                if(!"literal".equals(input.source()))require(value instanceof String && !((String)value).isBlank(),"上下文绑定需要变量名");
                inputs.put(input.port(),new Binding(input.source(),value));
                if("context".equals(input.source()) && !produced.contains(value)) {
                    var old=variables.putIfAbsent((String)value,new Variable(port.type(),false));require(old==null || old.type().equals(port.type()),"上下文变量类型冲突");
                }
            }
            var checks=new ArrayList<Assertion>();checks.add(new Assertion("status","STATUS_EQUALS",null,call.expectedStatus()));
            sources.put(call.id()+"/status",new ExpectationSource("CODE","source/"+String.join(",",call.evidenceIds()),null));
            for(var check:call.checks()) {
                require(!"status".equals(check.id()),"status 为响应分支保留标识");
                var expected=CaseDesign.value(check.expectedJson());
                if(ContextAssertions.supports(check.kind())) {
                    var reference=ContextAssertions.reference(expected);
                    if(!produced.contains(reference.key())) {
                        var old=variables.putIfAbsent(reference.key(),new Variable(reference.type(),false));
                        require(old==null || old.type().equals(reference.type()),"断言上下文变量类型冲突");
                    }
                }
                checks.add(new Assertion(check.id(),check.kind(),check.path(),expected));
                sources.put(call.id()+"/"+check.id(),new ExpectationSource("CODE","source/"+String.join(",",call.evidenceIds()),null));
            }
            statuses.put(call.id(),call.expectedStatus());assertions.put(call.id(),checks);
            var node=new FlowNode(call.id(),op.method()+" "+op.path(),op.ref(),inputs,call.outputs(),List.of(),0);
            steps.add(new FlowStep(call.id(),node.label(),"SERIAL",List.of(node)));
            call.outputs().forEach(o->{require(produced.add(o.key()),"输出变量重复："+o.key());});
        }
        String key=hash(List.of(scopeHash,item.id(),item.execution()));
        var trace=new CaseDesign.Trace(item.id(),item.category(),item.runtimeConditions(),statuses,item.evidenceIds(),item.execution());
        var generation=new CaseGeneration(null,"SOURCE_DESIGN",key,null,null,item.id(),1,sources,List.of(),List.of("NOT_PROBED"),item.category(),key,String.join("；",item.runtimeConditions()),trace);
        var point=new TestPoint("design_"+item.id().replaceAll("[^A-Za-z0-9_-]","_"),item.title(),List.copyOf(statuses.keySet()),assertions,Map.of(),null,null,null,generation);
        return new Flow("design_"+UUID.randomUUID().toString().replace("-",""),0,item.title(),variables,null,List.of(),List.of(),List.of(point),steps);
    }
}
