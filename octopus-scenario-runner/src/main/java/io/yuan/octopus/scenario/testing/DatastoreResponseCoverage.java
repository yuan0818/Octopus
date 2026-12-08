package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** Server enumerates the contract; the model cannot declare a two-field subset to be complete. */
final class DatastoreResponseCoverage {
    record Field(String path,String type,boolean nullable,String limitation) {}
    record Entry(String callId,String path,String type,String state,List<String> checks,String reason) {}
    record Report(String itemId,boolean complete,List<Entry> fields) {}
    static List<Field> fields(Operation operation,Integer status) {
        var result=new ArrayList<Field>();
        var responses=operation.responseSchema();
        Object schema=responses==null?null:responses.getOrDefault(status.toString(),responses.getOrDefault(status/100+"XX",responses.get("default")));
        walk(schema,"$",false,0,result);
        return List.copyOf(result);
    }
    private static void walk(Object value,String path,boolean nullable,int depth,List<Field> result) {
        require(result.size()<500 && depth<=16,"响应契约过大，无法完整枚举；不能按部分字段生成一致性用例");
        if(!(value instanceof Map<?,?> schema)) {result.add(new Field(path,"unknown",nullable,"响应契约缺失"));return;}
        boolean optional=nullable || Boolean.TRUE.equals(schema.get("nullable")) || schema.get("type") instanceof List<?> types && types.contains("null");
        if(schema.containsKey("$ref") || schema.containsKey("oneOf") || schema.containsKey("anyOf") || schema.containsKey("allOf")) {
            result.add(new Field(path,"composed",optional,"需要展开引用或组合契约后逐字段覆盖"));return;
        }
        if(schema.get("properties") instanceof Map<?,?> properties && !properties.isEmpty()) {
            if(optional)result.add(new Field(path,"object",true,"可空对象需要整对象与 null 语义比较"));
            for(var e:properties.entrySet())walk(e.getValue(),path+"."+e.getKey(),false,depth+1,result);
            if(schema.containsKey("additionalProperties") && !Boolean.FALSE.equals(schema.get("additionalProperties")))result.add(new Field(path+".*","object",optional,"动态字段需要完整键集合比较"));
        } else if("array".equals(schema.get("type")) || schema.containsKey("items")) {
            result.add(new Field(path,"array",optional,"集合需要元素关联以及漏项、多项、重复项校验"));
            walk(schema.get("items"),path+"[*]",false,depth+1,result);
        } else {
            String type=Objects.toString(schema.get("type"),"unknown");
            if(schema.get("type") instanceof List<?> types)type=types.stream().filter(t->!"null".equals(t)).map(Object::toString).findFirst().orElse("null");
            String limitation=optional?"可空字段需要 null 与缺失语义比较":Set.of("string","integer","number","boolean").contains(type)?"":"字段类型尚不能完整比较";
            if(path.contains("[*]"))limitation="数组元素需按业务身份完整比较，不能只取第一项";
            result.add(new Field(path,type,optional,limitation));
        }
    }
    static void validateFullAssertion(Assertion assertion,Operation operation,Integer status) {
        require(status!=null,"完整响应需要明确 HTTP 状态");
        var call=new CaseDesign.Call("response",operation.ref(),List.of(),List.of(),status,List.of(new CaseDesign.Check(assertion.id(),assertion.kind(),assertion.path(),canonical(assertion.expected()))),List.of());
        var item=new ApiTestPlanningService.Item("response","response","NORMAL",List.of(),List.of(),List.of(),List.of(),"API",List.of(),new CaseDesign(List.of(call)));
        validate(inspect(item,Map.of(operation.ref(),operation),true));
    }
    static String path(String value,Operation operation,Integer status) {
        Object schema=operation.responseSchema().get(status.toString());
        boolean literalBody=schema instanceof Map<?,?> m && m.get("properties") instanceof Map<?,?> p && p.containsKey("body");
        return !literalBody && value!=null && (value.equals("$.body") || value.startsWith("$.body.") || value.startsWith("$.body["))?"$"+value.substring(6):value;
    }
    static Report inspect(ApiTestPlanningService.Item item,Map<String,Operation> operations,boolean requireQueryCoverage) {
        var entries=new ArrayList<Entry>();
        if(item.execution()==null)return new Report(item.id(),false,List.of());
        for(var call:item.execution().calls()) {
            var operation=operations.get(call.operationRef());
            var plans=new LinkedHashMap<String,VerificationPlan>();
            var full=new LinkedHashMap<String,ResponseVerification.Plan>();
            for(var check:call.checks())if(DatastoreChecks.RESPONSE.equals(check.kind()))full.put(check.id(),ResponseVerification.parse(check.expectedJson()));
            for(var check:call.checks())if(DatastoreChecks.KIND.equals(check.kind()))plans.put(check.id(),VerificationJson.parse(check.expectedJson()));
            boolean required=!full.isEmpty() || plans.values().stream().anyMatch(VerificationRules::responseComparison)
                    || requireQueryCoverage && call.expectedStatus()>=200 && call.expectedStatus()<300 && call.expectedStatus()!=204;
            if(!required)continue;
            var business=new LinkedHashMap<String,List<String>>();
            for(var e:plans.entrySet())if(VerificationRules.responseComparison(e.getValue())) {
                String key=String.valueOf(e.getValue().expect().value().value());
                call.outputs().stream().filter(o->o.key().equals(key)).forEach(o->business.computeIfAbsent(path(o.path(),operation,call.expectedStatus()),x->new ArrayList<>()).add(e.getKey()));
            }
            var contract=new LinkedHashMap<String,List<String>>();
            for(var check:call.checks())if(Set.of("JSON_EQUALS","JSON_EQUALS_CONTEXT").contains(check.kind()))
                contract.computeIfAbsent(path(check.path(),operation,call.expectedStatus()),x->new ArrayList<>()).add(check.id());
            Object responseSchema=operation.responseSchema().get(call.expectedStatus().toString());
            boolean wrapped=responseSchema instanceof Map<?,?> root && root.get("properties") instanceof Map<?,?> props && props.containsKey("data");
            for(var field:fields(operation,call.expectedStatus())) {
                boolean envelope=wrapped && Set.of("$.code","$.message","$.success").contains(field.path());
                if(!full.isEmpty()) {
                    for(var fullCheck:full.entrySet()) {
                        var mapping=ResponseVerification.coverage(fullCheck.getValue());
                        String type=mapping.get(field.path());
                        boolean json=mapping.entrySet().stream().anyMatch(e->"JSON".equals(e.getValue()) && (field.path().equals(e.getKey()) || field.path().startsWith(e.getKey()+".") || field.path().startsWith(e.getKey()+"[")));
                        boolean supported=!Set.of("composed","unknown").contains(field.type());
                        boolean array=!"array".equals(field.type()) || fullCheck.getValue().arrays().stream().anyMatch(a->a.path().equals(field.path()));
                        boolean covered=supported && array && (json || type!=null && (envelope || !"LITERAL".equals(type)));
                        entries.add(new Entry(call.id(),field.path(),field.type(),covered?"DATASTORE":"GAP",List.of(fullCheck.getKey()),
                            covered?"":!supported?field.limitation():!array?"缺少完整数组的身份键或顺序规则":"缺少存储字段映射，不能用业务常量代替"));
                    }
                    continue;
                }
                var checks=(envelope?contract:business).getOrDefault(field.path(),List.of());
                boolean covered=!checks.isEmpty() && (envelope || field.limitation().isBlank());
                entries.add(new Entry(call.id(),field.path(),field.type(),covered?envelope?"CONTRACT":"DATASTORE":"GAP",checks,
                        covered?"":envelope?"缺少响应包装字段的值断言":field.limitation().isBlank()?"缺少本次响应与存储字段的比较":Set.of("composed","unknown").contains(field.type())?field.limitation():"缺少 DATASTORE_RESPONSE 完整比较："+field.limitation()));
            }
        }
        return new Report(item.id(),entries.stream().noneMatch(e->"GAP".equals(e.state())),List.copyOf(entries));
    }
    /** Capability preflight does not validate or accept the proposed queries. Preserve them only as rejected reference data. */
    static Report contractLimits(ApiTestPlanningService.Item item,Map<String,Operation> operations,boolean required) {
        if(!required || item.execution()==null || item.execution().calls()==null || item.execution().calls().stream().anyMatch(c->c==null || c.expectedStatus()==null || !operations.containsKey(c.operationRef()) || c.checks()==null))return null;
        var calls=item.execution().calls().stream().map(c->new CaseDesign.Call(c.id(),c.operationRef(),c.inputs(),List.of(),c.expectedStatus(),
                c.checks().stream().filter(check->!DatastoreChecks.KIND.equals(check.kind())).toList(),c.evidenceIds())).toList();
        var structural=new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),item.missing(),new CaseDesign(calls),item.gaps());
        var report=inspect(structural,operations,true);
        return report.fields().stream().anyMatch(e->Set.of("composed","unknown").contains(e.type()))?report:null;
    }
    static boolean unsupported(Report report) {
        return report.fields().stream().anyMatch(e->"GAP".equals(e.state()) && !e.reason().startsWith("缺少"));
    }
    static ApiTestPlanningService.Item blocked(ApiTestPlanningService.Item item,Report report) {
        var missing=new ArrayList<>(item.missing());
        var gaps=new ArrayList<>(item.gaps()==null?List.<ApiTestPlanningService.Gap>of():item.gaps());
        for(var field:report.fields())if("GAP".equals(field.state())) {
            String reason=field.callId()+":"+field.path()+" — "+field.reason();
            if(!missing.contains(reason))missing.add(reason);
            var gap=new ApiTestPlanningService.Gap(field.reason().startsWith("缺少")?"SOURCE_CONTINUATION":"TOOL_UNSUPPORTED",reason);
            if(!gaps.contains(gap))gaps.add(gap);
        }
        return new ApiTestPlanningService.Item(item.id(),item.title(),item.category(),item.preconditions(),item.steps(),item.expected(),item.evidenceIds(),item.automation(),List.copyOf(missing),null,List.copyOf(gaps));
    }
    static void validate(Report report) {
        require(report.complete(),"完整返回体一致性覆盖不全："+String.join("；",report.fields().stream().filter(e->"GAP".equals(e.state())).map(e->e.callId()+":"+e.path()+"（"+e.reason()+"）").toList())+"。补齐检查；执行器不支持时保留明确 TOOL_UNSUPPORTED 缺口并将 execution 设为 null，不交付部分字段的可执行候选。");
    }
}
