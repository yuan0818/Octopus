package io.yuan.octopus.verification;

import java.util.*;
import java.util.regex.Pattern;

/** A bounded property path, shared by validation, execution and evidence capture. No recursive search. */
public final class JsonAssertionPaths {
    private static final Pattern TOKEN = Pattern.compile("\\.([A-Za-z_][A-Za-z0-9_]*)|\\[([0-9]+|\\*)]");
    private JsonAssertionPaths() {}

    public static boolean membership(String kind) {
        return "JSON_CONTAINS".equals(kind) || "JSON_CONTAINS_CONTEXT".equals(kind);
    }

    public static void validate(String path, boolean wildcard) {
        if (path == null || path.length() > 2000 || !path.matches("\\$(?:\\.[A-Za-z_][A-Za-z0-9_]*|\\[(?:[0-9]+|\\*)])*")
                || (!wildcard && path.contains("[*]")))
            throw new IllegalArgumentException("Unsupported JSON path: use explicit properties, indexes" + (wildcard ? " or [*]" : "") + ": " + path);
    }

    /** Legacy array + field references keep exactly the same target; new assertions put the property in path. */
    public static String target(String kind, String path, Object expected) {
        validate(path, membership(kind) || "JSON_EXISTS".equals(kind));
        if ("JSON_CONTAINS_CONTEXT".equals(kind) && expected instanceof Map<?, ?> ref && ref.get("field") != null) {
            String field = Objects.toString(ref.get("field"));
            if (!field.matches("[A-Za-z_][A-Za-z0-9_]*") || path.contains("[*]"))
                throw new IllegalArgumentException("数组属性请直接写入 path；旧 field 配置不能与通配路径同时使用");
            return path + "[*]." + field;
        }
        return membership(kind) && !path.contains("[*]") ? path + "[*]" : path;
    }

    public static Object select(Object document, String path) {
        validate(path, true);
        // The body prefix is an alias only when the response has no literal body property.
        if ((path.equals("$.body") || path.startsWith("$.body.") || path.startsWith("$.body["))
                && !(document instanceof Map<?, ?> map && map.containsKey("body"))) path = "$" + path.substring(6);
        List<Object> values = new ArrayList<>(); values.add(document);
        boolean projected = false;
        var tokens = TOKEN.matcher(path.substring(1));
        while (tokens.find()) {
            List<Object> next = new ArrayList<>();
            for (Object value : values) {
                if (tokens.group(1) != null) {
                    String key = tokens.group(1);
                    if (!(value instanceof Map<?, ?> map) || !map.containsKey(key)) throw new IllegalArgumentException("响应字段不存在");
                    next.add(map.get(key));
                } else {
                    if (!(value instanceof List<?> list)) throw new IllegalArgumentException("响应字段不是数组");
                    if ("*".equals(tokens.group(2))) next.addAll(list);
                    else {
                        int index = Integer.parseInt(tokens.group(2));
                        if (index >= list.size()) throw new IllegalArgumentException("响应数组下标不存在");
                        next.add(list.get(index));
                    }
                }
            }
            projected |= "*".equals(tokens.group(2));
            values = next;
        }
        return projected ? values : values.getFirst();
    }

    public static void requirePropertyValues(Object values) {
        if (!(values instanceof List<?> list) || list.stream().anyMatch(v -> v instanceof Map || v instanceof List))
            throw new IllegalArgumentException("包含断言必须定位到具体属性；对象/数组不能作为待比较元素");
    }

    /** Returns null for unknown schema information, never guesses a property from its value. */
    public static Object schemaAt(Object schema, String path) {
        validate(path, true);
        if ((path.equals("$.body") || path.startsWith("$.body.") || path.startsWith("$.body["))
                && !(schema instanceof Map<?, ?> m && m.get("properties") instanceof Map<?, ?> p && p.containsKey("body"))) path = "$" + path.substring(6);
        var tokens = TOKEN.matcher(path.substring(1));
        Object current = schema;
        while (tokens.find()) {
            if (!(current instanceof Map<?, ?> m)) return null;
            current = tokens.group(1) != null
                    ? m.get("properties") instanceof Map<?, ?> p ? p.get(tokens.group(1)) : null
                    : m.get("items");
        }
        return current;
    }
}
