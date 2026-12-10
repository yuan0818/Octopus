package io.yuan.octopus.verification;

import com.google.gson.*;
import java.util.*;
import static io.yuan.octopus.verification.VerificationRules.require;

/** Discovery and preparation share the parsers used by the JMeter executors. Preparation performs no I/O. */
public final class VerificationTools {
    public record Tool(String id, String title, String description, String assertionKind) {}
    public static final String VERSION = "1";
    public static final String STAGE = "RESPONSE_VERIFY";
    public static final List<Tool> ALL = List.of(
            new Tool("verify.response", "完整响应一致性校验", "按请求范围批量读取数据库或缓存，解析并组装完整预期响应，比较对象、空值、数组身份与时间；返回字段差异。", "DATASTORE_RESPONSE"),
            new Tool("verify.sql", "数据库检查", "查询本次业务记录，核对接口字段、记录数量或有依据的业务预期。", "DATASTORE_VERIFY"),
            new Tool("verify.redis", "缓存检查", "核对缓存内容、存在性或有效期；完整响应一致性优先使用 verify.response。", "DATASTORE_VERIFY"),
            new Tool("verify.kafka", "消息检查", "观察本次调用之后关联业务标识的新消息并验证字段。", "DATASTORE_VERIFY"));
    private static final Gson JSON = new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private VerificationTools() {}

    public static Tool get(String name) {
        return ALL.stream().filter(t -> (t.id()+"@"+VERSION).equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("不支持的验证工具或版本："+name));
    }

    public static Map<String,Object> prepare(String name, Map<String,Object> arguments) {
        var tool=get(name);
        require(arguments!=null && arguments.keySet().equals(Set.of("plan")) && arguments.get("plan") instanceof Map<?,?>,
                "验证工具需要 plan 对象，不能包含凭据或额外参数");
        String text=JSON.toJson(arguments.get("plan"));
        require(text.length()<=200_000,"验证计划过大");
        Object plan;
        if("verify.response".equals(tool.id())) plan=ResponseVerification.parse(text);
        else {
            var scalar=VerificationJson.parse(text);
            require(tool.id().equals("verify."+scalar.kind().toLowerCase(Locale.ROOT)),"验证计划与工具类型不一致");
            plan=scalar;
        }
        // The existing assertion/IR format is preserved, including explicit nulls and numeric values.
        var check=new LinkedHashMap<String,Object>();
        check.put("kind",tool.assertionKind());check.put("path",null);check.put("expectedJson",JSON.toJson(plan));
        return Map.of("tool",name,"state","NOT_EXECUTED","summary",tool.title(),"check",check,
                "next","将 check 加入本次调用的 checks 并指定 id；仍须通过环境 DDL、请求绑定及契约覆盖检查。运行时由 JMeter 执行，此结果不是业务通过。");
    }
}
