package io.yuan.octopus.verification;

import com.google.gson.*;
import com.google.gson.stream.*;
import java.io.StringReader;
import java.util.*;
import static io.yuan.octopus.verification.VerificationRules.require;

/** Reject unknown executable-looking fields before Gson can silently discard them. */
public final class VerificationJson {
    private static final Gson JSON=new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private VerificationJson() {}
    public static VerificationPlan parse(String json) {
        try {
            var reader=new JsonReader(new StringReader(json));reader.setStrictness(Strictness.STRICT);
            var root=JsonParser.parseReader(reader);
            require(reader.peek()==JsonToken.END_DOCUMENT,"验证计划后存在额外内容");
            object(root,Set.of("kind","connection","description","sql","redis","kafka","expect","timeoutMillis","retry"));
            var p=root.getAsJsonObject();
            VerificationRetry.validateJson(p.get("retry"));
            object(p.get("connection"),Set.of("repositoryKey","modulePath","connectionId"));
            if(p.has("timeoutMillis")) {
                require(p.get("timeoutMillis").isJsonPrimitive() && p.getAsJsonPrimitive("timeoutMillis").isNumber(),"验证等待时间必须为整数");
                var timeout=p.get("timeoutMillis").getAsBigDecimal();
                require(timeout.stripTrailingZeros().scale()<=0 && timeout.compareTo(java.math.BigDecimal.valueOf(1000))>=0
                        && timeout.compareTo(java.math.BigDecimal.valueOf(30000))<=0,"验证等待时间必须为 1000–30000 毫秒的整数");
            }
            if(p.has("sql") && !p.get("sql").isJsonNull()) {
                var sql=object(p.get("sql"),Set.of("table","columns","count","where"));
                require(sql.has("count") && sql.get("count").isJsonPrimitive() && sql.getAsJsonPrimitive("count").isBoolean(),"count 必须为布尔值");
                require(sql.has("where") && sql.get("where").isJsonArray(),"SQL 过滤条件必须为数组");
                for(var filter:sql.getAsJsonArray("where"))binding(object(filter,Set.of("column","operator","value")).get("value"));
            }
            if(p.has("redis") && !p.get("redis").isJsonNull())binding(object(p.get("redis"),Set.of("command","keyPrefix","key","field")).get("key"));
            if(p.has("kafka") && !p.get("kafka").isJsonNull())binding(object(p.get("kafka"),Set.of("topic","key")).get("key"));
            binding(object(p.get("expect"),Set.of("path","operator","value")).get("value"));
            var plan=JSON.fromJson(root,VerificationPlan.class);VerificationRules.validate(plan);return plan;
        } catch(java.io.IOException | JsonParseException | IllegalStateException e) {throw new IllegalArgumentException("验证计划不是完整的结构化 JSON",e);}
    }
    private static void binding(JsonElement value) {
        if(value!=null && !value.isJsonNull())object(value,Set.of("source","value"));
    }
    private static JsonObject object(JsonElement value,Set<String> allowed) {
        require(value!=null && value.isJsonObject(),"验证结构需要对象");
        var object=value.getAsJsonObject();require(allowed.containsAll(object.keySet()),"验证计划包含未支持的字段，不接受 SQL/脚本或连接参数");return object;
    }
}
