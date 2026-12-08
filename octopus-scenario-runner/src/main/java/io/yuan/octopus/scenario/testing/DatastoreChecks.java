package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import java.util.*;

/** Keeps datastore oracles in the existing reviewed TestPoint/IR, without changing old revision hashes. */
public final class DatastoreChecks {
    public static final String KIND = "DATASTORE_VERIFY";
    public static final String RESPONSE = "DATASTORE_RESPONSE";
    public static boolean supports(String kind) {return KIND.equals(kind) || RESPONSE.equals(kind);}
    public static ResponseVerification.Plan response(Assertion a) {return ResponseVerification.parse(canonical(a.expected()));}
    public static List<VerificationPlan> reads(Assertion a) {return RESPONSE.equals(a.kind())?response(a).reads().stream().map(ResponseVerification.Read::query).toList():List.of(plan(a));}
    private DatastoreChecks() {}
    public static VerificationPlan plan(Assertion assertion) {
        return VerificationJson.parse(canonical(assertion.expected()));
    }
    public static String capability(VerificationPlan p) { return "verify." + p.kind().toLowerCase(Locale.ROOT); }
    public static String key(VerificationPlan.Source source) { return hash(source); }
    public static List<Assertion> of(Step step) { return step.assertions().stream().filter(a -> supports(a.kind())).toList(); }
    public static void requestBindings(ResponseVerification.Plan plan,Map<String,Binding> inputs) {
        var requestKeys=inputs.values().stream().filter(b->"context".equals(b.source())).map(b->String.valueOf(b.value())).collect(java.util.stream.Collectors.toSet());
        for(var read:plan.reads())for(var value:VerificationRules.values(read.query()))if(VerificationRules.reference(value))
            IrValidator.require("context".equals(value.source()) && requestKeys.contains(String.valueOf(value.value())),"完整响应查询范围只能引用本次请求绑定，不能用响应值筛选后再自证一致");
    }
    public static void bindings(VerificationPlan p, String step, Map<String,Variable> variables,
                                Map<String,String> producers, Set<String> dependencies) {
        for (var value : VerificationRules.values(p)) if (VerificationRules.reference(value)) {
            String key = String.valueOf(value.value()); var declaration = variables.get(key);
            IrValidator.require(declaration != null && Set.of("string", "integer", "number", "boolean").contains(declaration.type()), "验证变量不存在或不是普通值: " + key);
            String producer = producers.get(key);
            if("response".equals(value.source())) IrValidator.require(step.equals(producer) && !declaration.sensitive(),
                    "API 一致性预期必须来自本次调用的普通响应输出："+key);
            // These checks execute after HTTP response extraction, so same-step outputs are available.
            if (producer != null && !producer.equals(step)) dependencies.add(producer);
        }
        VerificationRules.variables(p,variables.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,e->e.getValue().type())));
    }
    public static void responseBindings(VerificationPlan plan, List<Output> outputs) {
        if(!VerificationRules.responseComparison(plan)) return;
        String key=String.valueOf(plan.expect().value().value());
        IrValidator.require(outputs.stream().anyMatch(o->key.equals(o.key()) && !o.sensitive()
                && Set.of("string","integer","number","boolean").contains(o.type())), "API 一致性预期必须来自本次调用的普通响应输出："+key);
    }
    public static void entityBindings(VerificationPlan plan,Map<String,Binding> inputs,List<Output> outputs) {
        if(!VerificationRules.responseComparison(plan))return;
        var current=new HashSet<String>();
        inputs.values().stream().filter(b->"context".equals(b.source())).forEach(b->current.add(String.valueOf(b.value())));
        outputs.stream().filter(o->!o.sensitive()).forEach(o->current.add(o.key()));
        boolean linked=plan.sql()!=null?plan.sql().where().stream().anyMatch(f->"EQ".equals(f.operator()) && f.value()!=null
                && "context".equals(f.value().source()) && current.contains(String.valueOf(f.value().value())))
                :current.contains(String.valueOf(plan.redis().key().value()));
        IrValidator.require(linked,"一致性查询必须关联本次请求绑定或响应输出，不能只按无关环境变量定位其他实体");
    }
}
