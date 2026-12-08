package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.JsonAssertionPaths;
import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;
import static io.yuan.octopus.scenario.testing.IrValidator.require;

/** One targeting rule for model designs, compiled IR and manually authored assertions. */
public final class PropertyAssertions {
    public static final Set<String> KINDS = Set.of("JSON_EQUALS", "JSON_EXISTS", "JSON_CONTAINS", "JSON_EQUALS_CONTEXT", "JSON_CONTAINS_CONTEXT");
    private PropertyAssertions() {}

    public static String target(Assertion assertion) {
        require(assertion != null && assertion.kind() != null && KINDS.contains(assertion.kind()), "不支持的属性断言");
        String target = JsonAssertionPaths.target(assertion.kind(), assertion.path(), assertion.expected());
        if (ContextAssertions.supports(assertion.kind())) {
            var ref = ContextAssertions.reference(assertion.expected());
            require("JSON_CONTAINS_CONTEXT".equals(assertion.kind()) || ref.field() == null, "相等断言应在 path 中指定属性");
            if (JsonAssertionPaths.membership(assertion.kind()))
                require(!Set.of("object", "array").contains(ref.type()), "包含断言必须比较具体属性的值，不能比较整个对象/数组");
        } else if (JsonAssertionPaths.membership(assertion.kind()))
            require(!(assertion.expected() instanceof Map || assertion.expected() instanceof List), "包含断言必须比较具体属性的值，不能比较整个对象/数组");
        return target;
    }

    public static void validate(Assertion assertion, Operation operation, Integer status) {
        String path = target(assertion);
        if (!JsonAssertionPaths.membership(assertion.kind()) || operation.responseSchema() == null || status == null) return;
        Object schema = operation.responseSchema().getOrDefault(status.toString(), operation.responseSchema().getOrDefault((status / 100) + "XX", operation.responseSchema().get("default")));
        Object field = JsonAssertionPaths.schemaAt(schema, path);
        if (field instanceof Map<?, ?> map) {
            Object type = map.get("type");
            require(!"object".equals(type) && !"array".equals(type) && !(type instanceof List<?> types && (types.contains("object") || types.contains("array")))
                    && !map.containsKey("properties") && !map.containsKey("items"), "包含断言仍指向对象/数组；请继续指定具体属性：" + path);
        }
    }
}
