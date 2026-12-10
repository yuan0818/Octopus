package io.yuan.octopus.scenario.testing;

import java.util.*;
import org.springframework.stereotype.Service;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Compiles each independent design separately. No default status, model reinterpretation or business IO. */
@Service
public class DesignedCaseCompiler {
    @org.springframework.beans.factory.annotation.Autowired(required=false) private RequirementStore requirements;
    private final RepositoryPlanningContext repositories;
    private final BusinessKnowledgeStore knowledge;
    @org.springframework.beans.factory.annotation.Autowired private ProjectContextService projectContexts;
    public DesignedCaseCompiler(RepositoryPlanningContext repositories,BusinessKnowledgeStore knowledge) {this.repositories=repositories;this.knowledge=knowledge;}
    public List<OrderedFlowPlanningService.Candidate> compile(ApiTestPlanningService.Result design,String model) {
        return compile(design,model,null);
    }
    public List<OrderedFlowPlanningService.Candidate> compile(ApiTestPlanningService.Result design,String model,String environment) {
        var datastore=DatastoreDesign.Context.empty();
        if(DatastoreDesign.required(design)) {
            require(projectContexts!=null && environment!=null && !environment.isBlank(),"生成数据验证需要已配置的执行环境");
            var backgrounds=new ArrayList<Map<String,Object>>();
            backgrounds.add(projectContexts.modelContext(design.scope().repositoryKey(),"",environment));
            var modules=design.testItems().stream().filter(i->i.execution()!=null).flatMap(i->i.execution().calls().stream()).flatMap(c->c.checks().stream())
                    .filter(c->DatastoreChecks.supports(c.kind())).flatMap(c->DatastoreChecks.reads(new Assertion(c.id(),c.kind(),c.path(),CaseDesign.value(c.expectedJson()))).stream()).map(p->p.connection().modulePath()).distinct().toList();
            for(String module:modules)if(!module.isEmpty()) {
                require(design.scope().modulePaths()==null || design.scope().modulePaths().isEmpty() || design.scope().modulePaths().contains(module),"验证连接模块不属于当前源码范围");
                backgrounds.add(projectContexts.modelContext(design.scope().repositoryKey(),module,environment));
            }
            datastore=DatastoreDesign.context(design.scope(),Map.of("configuredContexts",backgrounds));
        }
        var requested=design.testItems().stream().filter(i->i.execution()!=null).flatMap(i->i.execution().calls().stream()).map(CaseDesign.Call::operationRef).collect(java.util.stream.Collectors.toSet());
        var resolved=repositories.resolve(design.scope(),design.reply(),requested);
        var operations=new LinkedHashMap<String,Operation>();resolved.operations().forEach(o->operations.put(o.ref(),o));
        var result=new ArrayList<OrderedFlowPlanningService.Candidate>();
        var evidence=design.sources().stream().filter(s->!Set.of("UNSUPPORTED","SOURCE_INDEX").contains(s.kind())).map(RepositoryCatalogClient.SourceEvidence::id).collect(java.util.stream.Collectors.toSet());
        for(var proposed:design.testItems()) if(Set.of("API","INTEGRATION").contains(proposed.automation()) && proposed.execution()!=null) {
            var item=design.reads().stream().anyMatch(r->"ASSESS_STORAGE".equals(r.action()))?StorageVerification.attach(proposed,StorageVerification.reviews(design.reads())):proposed;
            CaseDesign.validate(item.execution(),operations.keySet(),evidence);
            if(requirements!=null)RequirementTrace.verify(requirements,item.execution());
            StorageVerification.requireComplete(StorageVerification.inspect(item.execution(),datastore));
            for(var call:item.execution().calls())for(var check:call.checks())if(DatastoreChecks.supports(check.kind()))
                for(var read:DatastoreChecks.reads(new Assertion(check.id(),check.kind(),check.path(),CaseDesign.value(check.expectedJson())))) DatastoreSchemaService.validate(read,DatastoreSchemaService.snapshots(design.reads(),environment));
            DatastoreResponseCoverage.validate(DatastoreResponseCoverage.inspect(item,operations,design.reads().stream().anyMatch(r->"READ_RESPONSE_FIELDS".equals(r.action()))));
            var flow=materialize(item,operations,hash(design.scope()),datastore);
            var used=flow.nodes().stream().map(FlowNode::operationRef).distinct().map(operations::get).map(knowledge::saveOperation).toList();
            var plan=new OrderedFlowPlanningService.Plan(item.title(),List.of(),item.runtimeConditions(),item.blockingGaps(),"已按设计 "+item.id()+" 生成独立用例，尚未执行");
            result.add(new OrderedFlowPlanningService.Candidate(flow,plan,model,used.stream().map(Operation::ref).toList(),hash(used),used,resolved.summary()));
        }
        return List.copyOf(result);
    }
    static Flow materialize(ApiTestPlanningService.Item item,Map<String,Operation> operations,String scopeHash) {
        return materialize(item,operations,scopeHash,DatastoreDesign.Context.empty());
    }
    static Flow materialize(ApiTestPlanningService.Item item,Map<String,Operation> operations,String scopeHash,DatastoreDesign.Context datastore) {
        if(item.execution().storageReviews()!=null)StorageVerification.requireComplete(StorageVerification.inspect(item.execution(),datastore));
        var steps=new ArrayList<FlowStep>();var variables=new LinkedHashMap<String,Variable>();var produced=new HashSet<String>();
        var completedOutputs=new LinkedHashMap<String,Variable>();
        var assertions=new LinkedHashMap<String,List<Assertion>>();var statuses=new LinkedHashMap<String,Integer>();
        var sources=new LinkedHashMap<String,ExpectationSource>();
        for(var call:item.execution().calls()) {
            var op=operations.get(call.operationRef());require(op!=null,"设计 API 不存在");
            require(!RequirementTrace.bindings(item.execution(),call.id(),"status").isEmpty() || op.responseSchema()!=null && op.responseSchema().containsKey(call.expectedStatus().toString()),"设计响应码未在该 API 契约声明");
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
                var assertion = new Assertion(check.id(),check.kind(),check.path(),expected);
                if(DatastoreChecks.supports(check.kind())) {
                    require(check.path()==null,"数据验证外层 path 必须为 null");
                    if(DatastoreChecks.RESPONSE.equals(check.kind()))DatastoreChecks.requestBindings(DatastoreChecks.response(assertion),inputs);
                    for(var plan:DatastoreChecks.reads(assertion)) {
                    var available=new LinkedHashMap<>(datastore.variables());available.putAll(variables);available.putAll(completedOutputs);
                    call.outputs().forEach(o->{require(!available.containsKey(o.key()),"数据验证输出覆盖已有变量："+o.key());available.put(o.key(),new Variable(o.type(),o.sensitive()));});
                    DatastoreDesign.validate(plan,datastore,available);
                    DatastoreChecks.responseBindings(plan,call.outputs());
                    DatastoreChecks.entityBindings(plan,inputs,call.outputs());
                    io.yuan.octopus.verification.VerificationRules.values(plan).stream().filter(io.yuan.octopus.verification.VerificationRules::reference).forEach(v->{
                        String key=String.valueOf(v.value());
                        if(!completedOutputs.containsKey(key) && call.outputs().stream().noneMatch(o->o.key().equals(key)))variables.putIfAbsent(key,available.get(key));
                    });
                }
                } else PropertyAssertions.validate(assertion,op,call.expectedStatus());
                checks.add(assertion);
                sources.put(call.id()+"/"+check.id(),new ExpectationSource("CODE","source/"+String.join(",",call.evidenceIds()),null));
            }
            statuses.put(call.id(),call.expectedStatus());assertions.put(call.id(),checks);
            var node=new FlowNode(call.id(),op.method()+" "+op.path(),op.ref(),inputs,call.outputs(),List.of(),0);
            steps.add(new FlowStep(call.id(),node.label(),"SERIAL",List.of(node)));
            call.outputs().forEach(o->{require(produced.add(o.key()),"输出变量重复："+o.key());completedOutputs.put(o.key(),new Variable(o.type(),o.sensitive()));});
        }
        if(item.execution().requirementChecks()!=null)for(var binding:item.execution().requirementChecks())for(String check:binding.checkIds()) {
            String refs=String.join(",",RequirementTrace.bindings(item.execution(),binding.callId(),check).stream().map(RequirementTrace.Binding::clauseRef).toList());
            sources.put(binding.callId()+"/"+check,new ExpectationSource("REQUIREMENT",refs,null));
        }
        String key=hash(List.of(scopeHash,item.id(),item.execution()));
        var trace=new CaseDesign.Trace(item.id(),item.category(),item.runtimeConditions(),statuses,item.evidenceIds(),item.execution());
        var generation=new CaseGeneration(null,"SOURCE_DESIGN",key,null,null,item.id(),1,sources,List.of(),List.of("NOT_PROBED"),item.category(),key,String.join("；",item.runtimeConditions()),trace);
        var point=new TestPoint("design_"+item.id().replaceAll("[^A-Za-z0-9_-]","_"),item.title(),List.copyOf(statuses.keySet()),assertions,Map.of(),null,null,null,generation);
        return new Flow("design_"+UUID.randomUUID().toString().replace("-",""),0,item.title(),variables,null,List.of(),List.of(),List.of(point),steps);
    }
}
