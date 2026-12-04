package io.yuan.octopus.scenario.testing;

import java.util.*;
import static io.yuan.octopus.scenario.testing.TestingJson.canonical;

/** Bound each model call without changing the stored source evidence or upstream memories. */
public final class ModelEvidenceContext {
    private static final com.google.gson.Gson WIRE_JSON = new com.google.gson.Gson();
    private ModelEvidenceContext() {}

    public static Map<String, Object> fit(Map<String, Object> original, Set<String> localSourceIds) {
        return fit(original,localSourceIds,io.yuan.octopus.infra.common.ModelContextLimits.defaultInputTokens());
    }
    public static Map<String,Object> fit(Map<String,Object> original,Set<String> localSourceIds,int inputTokens) {
        int budget=io.yuan.octopus.infra.common.ModelContextLimits.inputTokens(inputTokens);
        int target=budget-Math.min(1000,budget/10);
        var context = new LinkedHashMap<>(original);
        var memories = (List<StepMemoryService.View>) context.getOrDefault("upstreamMemories", List.of());
        // The exact bindings and outputs already live in path. Retain the reasoning and state,
        // without repeatedly sending evidence coordinates and copies of every earlier output.
        if (size(context)>budget && (memories.size() > 50 || size(memories) > budget/8)) {
            var recent = memories.subList(Math.max(0, memories.size() - 50), memories.size());
            int perMemory = 16_000 / Math.max(1, recent.size());
            context.put("upstreamMemories", recent.stream().map(view -> Map.of(
                    "id", view.id(), "nodeId", view.nodeId(), "state", view.state(),
                    "summary", clip(view.memory().summary(), perMemory / 2),
                    "decisions", clip(String.join("\n", view.memory().decisions()), perMemory / 2),
                    "questions", clip(String.join("\n", view.memory().questions()), perMemory / 4),
                    "instruction", "摘要可能截断；参数和输出以 path.upstreamOutputs、availableContext 为准，完整记忆保存在取证记录中。"
            )).toList());
        }
        if (size(context) > budget) {
            var sources = (List<RepositoryCatalogClient.SourceEvidence>) context.getOrDefault("sources",List.of());
            var compact = new ArrayList<>(sources.stream().map(s -> excerpt(s, 0)).toList());
            context.put("sources", compact);
            context.put("contextWarning", "部分源码预览因输入预算截断，当前接口和定向方法优先保留；截断或未提供部分不能作为断言依据。已保存的完整证据不受影响。");
            int remaining = target - size(context);
            var order = java.util.stream.IntStream.range(0, sources.size()).boxed().sorted(Comparator
                    .<Integer>comparingInt(i -> localSourceIds.contains(sources.get(i).id()) ? 0
                            : Set.of("METHOD_CODE", "FIELD_CODE").contains(sources.get(i).kind()) ? 1 : sources.get(i).truncated() ? 3 : 2)
                    .thenComparingInt(i -> sources.get(i).text().length())).toList();
            for (int i : order) {
                var source = sources.get(i);
                int low = 0, high = source.text().length();
                while (low < high) {
                    int middle = (low + high + 1) / 2;
                    if (size(source.text().substring(0, middle)) <= remaining) low = middle; else high = middle - 1;
                }
                compact.set(i, excerpt(source, low));
                remaining -= size(source.text().substring(0, low));
            }
        }
        // The gateway uses default Gson escaping, which can be larger than canonical JSON.
        if (size(context) > budget)
            throw new FlowFailure(FlowFailure.Code.CONTEXT_UNAVAILABLE, null, "当前步骤的结构与背景超过模型输入预算，请缩小链路范围");
        return context;
    }

    private static int size(Object value) { return io.yuan.octopus.infra.common.ModelContextLimits.estimateTokens(WIRE_JSON.toJson(com.google.gson.JsonParser.parseString(canonical(value)))); }
    private static String clip(String text, int length) { return text.length() <= length ? text : text.substring(0, length) + "…[截断]"; }
    private static RepositoryCatalogClient.SourceEvidence excerpt(RepositoryCatalogClient.SourceEvidence s, int length) {
        return new RepositoryCatalogClient.SourceEvidence(s.id(), s.projectId(), s.commitId(), s.filePath(), s.lineStart(), s.lineEnd(), s.kind(),
                s.text().substring(0, length), s.truncated() || length < s.text().length());
    }
}
