package io.yuan.octopus.infra.common;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/** Task-specific default playbooks. Saved administrator content takes precedence. */
public final class BuiltinSkillContent {
    private static final Set<String> LEGACY_IDS = Set.of(
            "code-review", "security-review", "change-summary", "pattern-extract");
    private static final Set<String> IDS = Set.of(
            "code-review", "security-review", "change-summary", "pattern-extract",
            "CREATE_FLOW", "EVOLVE_FLOW", "FILL_FLOW", "GENERATE_CASES", "GENERATE_API_DOCS", "RUN_SCENARIO",
            "REVIEW_CODE", "DIAGNOSE_RUN", "ANALYZE_REPOSITORY", "QUERY_REPOSITORY", "REGRESSION");

    private BuiltinSkillContent() {}

    public static Set<String> legacyIds() {
        return LEGACY_IDS;
    }

    public static String instructions(String id) {
        return read(id, ".md");
    }

    public static List<AgentCapability.Reference> references(String id) {
        String examples = read(id, ".examples.md");
        String title = examples.lines().findFirst().orElseThrow().replaceFirst("^#\\s+", "");
        return List.of(new AgentCapability.Reference(title, examples, "markdown"));
    }

    private static String read(String id, String suffix) {
        if (!IDS.contains(id)) throw new IllegalArgumentException("未知内置技能: " + id);
        String path = "/agent-skills/" + id + suffix;
        try (var input = BuiltinSkillContent.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("缺少内置技能内容: " + path);
            String content = new String(input.readAllBytes(), StandardCharsets.UTF_8).strip();
            if (content.isBlank()) throw new IllegalStateException("内置技能内容为空: " + path);
            return content;
        } catch (IOException e) {
            throw new IllegalStateException("无法读取内置技能内容: " + path, e);
        }
    }
}
