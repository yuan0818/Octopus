package io.yuan.octopus.infra.common;

import java.util.*;

/** Server-owned output contracts shared by repository planning and execution. */
public final class RepositoryAnalysisOutput {
    public static final String VERSION = "repository-output@2";
    private RepositoryAnalysisOutput() {}

    public static String name(String stage) {
        return switch (stage) {
            case "PLAN" -> "repository_plan";
            case "ANALYZE" -> "repository_decision";
            case "SYNTHESIZE" -> "repository_synthesis";
            default -> throw new IllegalArgumentException("未知仓库分析阶段");
        };
    }

    public static Map<String, Object> schema(String stage) {
        return schema(stage, null);
    }

    /** Bind reference values to this invocation; an empty whitelist allows only empty reference arrays. */
    public static Map<String, Object> schema(String stage, List<String> evidenceIds) {
        Map<String, Object> references = evidenceIds == null ? strings() : evidenceIds.isEmpty()
                ? Map.of("type", "array", "items", string(), "maxItems", 0)
                : array(Map.of("type", "string", "enum", List.copyOf(evidenceIds)));
        return switch (stage) {
            case "PLAN" -> object("summary", string(), "tasks", array(object(
                    "id", string(), "title", string(), "modulePaths", strings(),
                    "objective", string(), "dependsOn", strings(), "configurationObjective", string())));
            case "ANALYZE" -> object("action", Map.of("type", "string", "enum", List.of("LIST", "READ", "DONE")),
                    "files", nullable(strings()), "prefix", nullable(string()), "query", nullable(string()),
                    "offset", nullable(Map.of("type", "integer")), "memory", nullable(report(references)));
            case "SYNTHESIZE" -> object("coveredTaskIds", strings(), "report", report(references));
            default -> throw new IllegalArgumentException("未知仓库分析阶段");
        };
    }

    private static Map<String, Object> report(Map<String, Object> references) {
        return object("summary", string(), "modules", array(object("modulePath", string(), "role", string(), "evidenceIds", references)),
                "rules", array(object("title", string(), "kind", string(), "description", string(),
                        "modulePaths", strings(), "clientPreparation", strings(), "evidenceIds", references, "uncertainties", strings())),
                "questions", strings());
    }

    private static Map<String, Object> string() { return Map.of("type", "string"); }
    private static Map<String, Object> strings() { return array(string()); }
    private static Map<String, Object> array(Map<String, Object> items) { return Map.of("type", "array", "items", items); }
    private static Map<String, Object> nullable(Map<String, Object> schema) {
        var copy = new LinkedHashMap<>(schema);
        copy.put("type", List.of(schema.get("type"), "null"));
        return copy;
    }
    private static Map<String, Object> object(Object... entries) {
        var properties = new LinkedHashMap<String, Object>();
        for (int i = 0; i < entries.length; i += 2) properties.put((String) entries[i], entries[i + 1]);
        return Map.of("type", "object", "properties", properties, "required", List.copyOf(properties.keySet()), "additionalProperties", false);
    }
}
