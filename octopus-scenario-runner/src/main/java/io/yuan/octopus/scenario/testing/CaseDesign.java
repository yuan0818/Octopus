package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Versioned, executable intent. Narrative cannot substitute for these independent oracles. */
public record CaseDesign(List<Call> calls,List<StorageVerification.Obligation> storageChecks,List<StorageVerification.Review> storageReviews,List<RequirementTrace.Binding> requirementChecks,Requirements.Snapshot requirementSnapshot) {
    public CaseDesign(List<Call> calls,List<StorageVerification.Obligation> storageChecks,List<StorageVerification.Review> storageReviews){this(calls,storageChecks,storageReviews,null,null);}
    public CaseDesign(List<Call> calls) {this(calls,null,null);}
    public record Input(String port,String source,String valueJson) {}
    public record Check(String id,String kind,String path,String expectedJson) {}
    public record Call(String id,String operationRef,List<Input> inputs,List<Output> outputs,
                       Integer expectedStatus,List<Check> checks,List<String> evidenceIds) {}
    public record Trace(String designItemId,String category,List<String> preconditions,
                        Map<String,Integer> expectedStatuses,List<String> evidenceIds,CaseDesign intent) {
        public Trace(String id,String category,List<String> preconditions,Map<String,Integer> statuses,List<String> evidenceIds){this(id,category,preconditions,statuses,evidenceIds,null);}
    }

    public static Object value(String json) {
        require(json!=null && !json.isBlank(),"预期/参数值未提供；显式 null 请填写 JSON 文本 null");
        try {
            var reader=new com.google.gson.stream.JsonReader(new java.io.StringReader(json));
            reader.setStrictness(com.google.gson.Strictness.STRICT);
            var value=com.google.gson.JsonParser.parseReader(reader);
            require(reader.peek()==com.google.gson.stream.JsonToken.END_DOCUMENT,"JSON 值后存在额外内容");
            return TestingJson.GSON.fromJson(value,Object.class);
        } catch(java.io.IOException | com.google.gson.JsonParseException e) {throw new IllegalArgumentException("参数或预期不是完整 JSON 值",e);}
    }
    public static void validate(CaseDesign design,Set<String> operations,Set<String> evidence) {
        require(design!=null && design.calls()!=null && !design.calls().isEmpty() && design.calls().size()<=30,"可执行设计需要 1–30 个调用");
        var ids=new HashSet<String>();
        for(var call:design.calls()) {
            require(call!=null,"设计调用缺失");IrValidator.identifier(call.id(),"design call");
            require(ids.add(call.id()) && operations.contains(call.operationRef()),"设计调用重复或 API 不属于所选版本");
            require(call.expectedStatus()!=null && call.expectedStatus()>=100 && call.expectedStatus()<=599,"设计必须明确选择有依据的响应状态");
            require(call.inputs()!=null && call.outputs()!=null && call.checks()!=null,"设计输入、输出和断言数组不能缺失");
            require(call.evidenceIds()!=null && !call.evidenceIds().isEmpty() && evidence.containsAll(call.evidenceIds()),"设计调用必须引用已读取的源码证据");
            var ports=new HashSet<String>();
            for(var input:call.inputs()) {require(input!=null && input.port()!=null && ports.add(input.port()) && Set.of("literal","context","secret").contains(input.source()),"设计输入绑定无效");value(input.valueJson());}
            var checks=new HashSet<String>();
            for(var check:call.checks()) {
                require(check!=null && checks.add(check.id()) && (PropertyAssertions.KINDS.contains(check.kind()) || DatastoreChecks.supports(check.kind())),"设计断言类型或编号无效");
                IrValidator.identifier(check.id(),"design assertion");
                var assertion=new Assertion(check.id(),check.kind(),check.path(),value(check.expectedJson()));
                if(DatastoreChecks.supports(check.kind())) {
                    require(check.path()==null,"数据验证的外层 path 必须为 null，业务结果路径写在 expect.path");
                    DatastoreChecks.reads(assertion);
                } else PropertyAssertions.target(assertion);
            }
        }
        RequirementTrace.validate(design);
        if(design.storageReviews()!=null)StorageVerification.validateEmbedded(design,evidence);
    }
    /** A later phase may add checks, but cannot change the chosen response branch or omit design calls. */
    public static void validateTrace(Flow flow) {
        for(var point:flow.testPoints()) if(point.design()!=null) {
            var trace=point.design();
            if(trace.intent()!=null)RequirementTrace.validate(trace.intent());
            require(trace.expectedStatuses()!=null && new HashSet<>(point.covers()).equals(trace.expectedStatuses().keySet()),"测试执行范围与设计不一致");
            var actual=OrderedFlows.prefix(flow,point).stream().flatMap(g->g.calls().stream()).map(FlowNode::id).collect(java.util.stream.Collectors.toSet());
            require(actual.equals(trace.expectedStatuses().keySet()),"用例包含其他设计的调用或遗漏前置调用");
            trace.expectedStatuses().forEach((id,status)->{
                var checks=point.assertions().getOrDefault(id,List.of()).stream().filter(a->"STATUS_EQUALS".equals(a.kind())).toList();
                require(checks.size()==1 && checks.getFirst().expected() instanceof Number n && n.intValue()==status,"设计 "+trace.designItemId()+" / "+id+" 的预期响应分支被改变");
            });
            if(trace.intent()!=null)require(OrderedFlows.prefix(flow,point).stream().flatMap(group->group.calls().stream()).map(FlowNode::id).toList().equals(trace.intent().calls().stream().map(Call::id).toList()),"设计调用顺序被改变");
            if(trace.intent()!=null)for(var call:trace.intent().calls()) {
                var node=flow.nodes().stream().filter(n->call.id().equals(n.id())).findFirst().orElseThrow();
                require(call.operationRef().equals(node.operationRef()),"设计 API 版本被改变");
                var inputs=new LinkedHashMap<>(node.inputs());inputs.putAll(point.inputOverrides().getOrDefault(call.id(),Map.of()));
                for(var input:call.inputs())require(TestingJson.canonical(new Binding(input.source(),value(input.valueJson()))).equals(TestingJson.canonical(inputs.get(input.port()))),"设计 "+trace.designItemId()+" 输入条件被改变："+input.port());
                for(var check:call.checks()) {
                    var expected=new Assertion(check.id(),check.kind(),check.path(),value(check.expectedJson()));
                    require(point.assertions().getOrDefault(call.id(),List.of()).stream().anyMatch(a->TestingJson.canonical(expected).equals(TestingJson.canonical(a))),"设计 "+trace.designItemId()+" 字段预期被遗漏或改变："+check.id());
                }
            }
        }
    }
}
