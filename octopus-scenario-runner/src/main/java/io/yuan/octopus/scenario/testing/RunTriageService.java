package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.IrValidator.require;
import static io.yuan.octopus.scenario.testing.TestingJson.*;
import static io.yuan.octopus.scenario.testing.TestingModel.*;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Phase 1D：对 FAIL / INCONCLUSIVE 运行做 LLM 建议性分析。
 * <p>
 * 边界（与流程补全一致）：
 * <ul>
 *   <li><b>只作建议</b>：结果单独保存在 {@code business_run_triage}，从不修改运行的 state / verdict。</li>
 *   <li><b>有界的完整证据</b>：失败步骤及为其提供输入的前序步骤发送已脱敏的实际请求、响应与检查值；
 *       其余采样只发送摘要。总量受 {@code scenario.testing.evidence.triage-context-chars} 限制，
 *       被截断或省略的证据以 evidenceCompleteness 与 EVIDENCE_INCOMPLETE 信号标明。不发送凭据或初始上下文实际值。</li>
 *   <li><b>严格输出</b>：模型输出必须符合固定 JSON 结构，引用的 stepId / assertionId 必须真实存在，否则拒绝并不保存。</li>
 *   <li><b>确定性信号先行</b>：平台先按规则给出信号（基础设施错误、非 HTTP 状态码、5xx、被阻断步骤等）一并提供给模型和用户。</li>
 * </ul>
 */
@Service
public class RunTriageService {

    public static final Set<String> CATEGORIES = Set.of(
            "PRODUCT_DEFECT", "TEST_DATA", "ENVIRONMENT", "ORACLE_OUTDATED", "TEST_DEFINITION", "FLAKY", "UNKNOWN");
    public static final Set<String> CONFIDENCE = Set.of("LOW", "MEDIUM", "HIGH");
    private static final int MAX_EVIDENCE_CHARS = 30_000;
    /** Room kept for deterministic signals added after the samples are budgeted. */
    private static final int SIGNAL_RESERVE_CHARS = 4_000;
    /** Sized exactly as the review-agent gateway serializes the context (default Gson HTML escaping). */
    private static final com.google.gson.Gson GATEWAY_JSON = new com.google.gson.Gson();
    private static final List<String> COMPLETENESS_ORDER = List.of("COMPLETE", "SUMMARY_ONLY", "TRUNCATED", "TYPE_EXCLUDED", "BUDGET_EXCLUDED", "UNAVAILABLE");

    @org.springframework.beans.factory.annotation.Value("${scenario.testing.evidence.triage-context-chars:0}")
    private int triageContextChars = io.yuan.octopus.infra.common.ModelContextLimits.DEFAULT_TRIAGE_CONTEXT_CHARS;

    @jakarta.annotation.PostConstruct
    void validateTriageBudget() {
        require(triageContextChars == 0 || triageContextChars >= io.yuan.octopus.infra.common.ModelContextLimits.MIN_TRIAGE_CONTEXT_CHARS
                && triageContextChars <= io.yuan.octopus.infra.common.ModelContextLimits.MAX_TRIAGE_CONTEXT_CHARS,
                "scenario.testing.evidence.triage-context-chars 必须为 0（随模型窗口）或在 "
                        + io.yuan.octopus.infra.common.ModelContextLimits.MIN_TRIAGE_CONTEXT_CHARS + "–"
                        + io.yuan.octopus.infra.common.ModelContextLimits.MAX_TRIAGE_CONTEXT_CHARS + " 之间");
    }
    void triageContextChars(int chars) { triageContextChars = chars; validateTriageBudget(); }

    public record FailedCheck(String stepId, String assertionId, String explanation) {}

    public record Triage(String category, String confidence, String summary, List<FailedCheck> failedChecks,
                         List<String> evidence, List<String> suggestedActions, List<String> questions) {}

    public record View(String runId, Triage triage, List<String> deterministicSignals, String model, String createdAt, boolean advisory) {}

    private final BusinessTestRunRepository runs;
    private final BusinessTestScenarioRepository scenarios;
    private final BusinessKnowledgeStore knowledge;
    private final FlowModelClient models;
    private final RunTriageRepository triages;
    private final SuggestionMetricsService metrics;

    public RunTriageService(BusinessTestRunRepository runs, BusinessTestScenarioRepository scenarios,
                            BusinessKnowledgeStore knowledge, FlowModelClient models, RunTriageRepository triages,
                            SuggestionMetricsService metrics) {
        this.runs = runs;
        this.scenarios = scenarios;
        this.knowledge = knowledge;
        this.models = models;
        this.triages = triages;
        this.metrics = metrics;
    }

    public Optional<View> get(String runId) {
        return triages.findById(runId).map(t -> {
            var run = runs.findById(runId).orElse(null);
            return new View(runId, read(t.triageJson, Triage.class), run == null ? List.of() : signals(run, report(run)),
                    t.model, t.createdAt.toString(), true);
        });
    }

    public View triage(String runId,String model) {return triage(runId,model,null);}
    public View triage(String runId, String model,String skillGuidance) {
        BusinessTestRun run = runs.findById(runId).orElseThrow(() -> new IllegalArgumentException("Unknown run"));
        require(!Set.of("QUEUED", "RUNNING").contains(run.state), "运行尚未结束");
        require(Set.of("FAIL", "INCONCLUSIVE").contains(run.verdict), "只分析 FAIL / INCONCLUSIVE 的运行");
        var scenario = scenarios.findById(run.scenarioId).orElseThrow(() -> new IllegalArgumentException("Unknown scenario"));
        TestIR ir = read(scenario.irJson, TestIR.class);
        JmeterProcessExecutor.Result report = report(run);
        List<String> signals = signals(run, report);

        Map<String, Object> context = new LinkedHashMap<>();
        Map<String, Object> runInfo = new LinkedHashMap<>();
        runInfo.put("id", run.id);
        runInfo.put("state", run.state);
        runInfo.put("verdict", run.verdict);
        runInfo.put("error", run.error);
        if (report != null) {
            runInfo.put("executionComplete", report.executionComplete());
            runInfo.put("cleanupStatus", report.cleanupStatus());
        }
        context.put("run", runInfo);
        context.put("steps", steps(ir));
        context.put("samples", List.of());
        context.put("calls", report == null ? List.of() : report.calls());
        context.put("deterministicSignals", signals);
        context.put("changeEvidence", evidence(ir));
        if(skillGuidance!=null)context.put("taskGuidance",skillGuidance);
        var budgeted = budgetSamplesForModel(report, ir, context,
                io.yuan.octopus.infra.common.ModelContextLimits.inputTokens(models.inputTokenBudget(model)), triageContextChars);
        context.put("samples", budgeted.samples());
        signals.addAll(budgeted.signals());

        long started = System.nanoTime();
        FlowModelClient.Response response;
        try {
            response = models.runTriage(model, context);
        } catch (RuntimeException e) {
            metrics.record("RUN_TRIAGE", "FAILED", model, runId, elapsedMs(started), null, null, failureCode(e));
            throw e;
        }
        Triage triage;
        try {
            triage = parse(response.content(), ir);
        } catch (IllegalArgumentException e) {
            metrics.record("RUN_TRIAGE", "FAILED", response.model(), runId, elapsedMs(started),
                    response.content() == null ? 0 : response.content().length(), null, "MODEL_RESPONSE_INVALID");
            throw new IllegalArgumentException("模型输出不符合失败分析格式，未保存：" + e.getMessage());
        }
        metrics.record("RUN_TRIAGE", "GENERATED", response.model(), runId, elapsedMs(started),
                response.content().length(), triage.failedChecks().size(), null);

        RunTriage entity = triages.findById(runId).orElseGet(RunTriage::new);
        entity.runId = runId;
        entity.category = triage.category();
        entity.confidence = triage.confidence();
        entity.triageJson = canonical(triage);
        entity.model = response.model();
        entity.createdAt = Instant.now();
        triages.save(entity);
        return new View(runId, triage, signals, response.model(), entity.createdAt.toString(), true);
    }

    // ------------------------------------------------------------------ context

    record BudgetedSamples(List<Map<String, Object>> samples, List<String> signals) {}

    /** Retain the evidence priority policy while checking the multilingual token cost of the whole packet. */
    static BudgetedSamples budgetSamplesForModel(JmeterProcessExecutor.Result report, TestIR ir,
                                                Map<String,Object> context, int inputTokens, int characterCap) {
        int chars = inputTokens * 3;
        if (characterCap > 0) chars = Math.min(chars, characterCap);
        for (int attempt = 0; attempt < 12; attempt++) {
            var result = budgetSamples(report, ir, context, chars);
            var packet = new LinkedHashMap<>(context);
            packet.put("samples", result.samples());
            var signals = new ArrayList<>((List<String>) context.getOrDefault("deterministicSignals", List.of()));
            signals.addAll(result.signals());
            packet.put("deterministicSignals", signals);
            int tokens = io.yuan.octopus.infra.common.ModelContextLimits.estimateJsonTokens(packet);
            if (tokens <= inputTokens && (characterCap <= 0 || size(packet) <= characterCap)) return result;
            chars = Math.max(0, (int)((long)chars * inputTokens / Math.max(1, tokens) * 9 / 10));
        }
        throw new FlowFailure(FlowFailure.Code.CONTEXT_UNAVAILABLE, null, "失败诊断的步骤与背景超过模型输入预算，请缩小诊断范围");
    }

    /**
     * Allocates the triage budget: (a) samples of failed steps and (b) samples of steps feeding their inputs get the full
     * redacted request, response and check values, cut to fit when needed; (c) all others get a summary. The list keeps
     * execution order. Samples that do not fit at all are omitted and reported.
     */
    static BudgetedSamples budgetSamples(JmeterProcessExecutor.Result report, TestIR ir, Map<String, Object> context, int budget) {
        List<JmeterProcessExecutor.Sample> samples = report == null || report.samples() == null ? List.of()
                : report.samples().stream().limit(500).toList();
        int remaining = budget - size(context) - SIGNAL_RESERVE_CHARS;
        Set<String> failedSteps = new LinkedHashSet<>();
        samples.stream().filter(sample -> !sample.success()).map(sample -> stepId(sample.label())).filter(Objects::nonNull).forEach(failedSteps::add);
        Set<String> feeding = feedingSteps(ir, failedSteps);
        List<Integer> order = new ArrayList<>();
        // a: failing samples first, then the other samples of failed steps; latest attempts first.
        for (int i = samples.size() - 1; i >= 0; i--) if (!samples.get(i).success()) order.add(i);
        for (int i = samples.size() - 1; i >= 0; i--) if (samples.get(i).success() && failedSteps.contains(stepId(samples.get(i).label()))) order.add(i);
        int detailed = order.size();
        // b: steps that produced the failed steps' context inputs, nearest first.
        for (int i = samples.size() - 1; i >= 0; i--) if (!order.contains(i) && feeding.contains(stepId(samples.get(i).label()))) order.add(i);
        int withEvidence = order.size();
        for (int i = 0; i < samples.size(); i++) if (!order.contains(i)) order.add(i);

        Map<Integer, Map<String, Object>> rows = new HashMap<>();
        int omitted = 0;
        for (int rank = 0; rank < order.size(); rank++) {
            int index = order.get(rank);
            var row = summary(samples.get(index), rank < withEvidence ? "BUDGET_EXCLUDED" : "SUMMARY_ONLY");
            int cost = size(row) + 1;
            if (cost <= remaining) { rows.put(index, row); remaining -= cost; } else omitted++;
        }
        List<String> signals = new ArrayList<>();
        for (int rank = 0; rank < withEvidence; rank++) {
            int index = order.get(rank);
            var summary = rows.get(index);
            if (summary == null) continue;
            var sample = samples.get(index);
            var full = full(sample, summary, remaining);
            if (full != null) {
                remaining -= size(full) - size(summary);
                rows.put(index, full);
            }
            String completeness = (String) rows.get(index).get("evidenceCompleteness");
            if (!"COMPLETE".equals(completeness) && !completeness.equals(captureCompleteness(sample)) && rank < detailed && signals.size() < 10)
                signals.add("EVIDENCE_INCOMPLETE: " + sample.label() + " → " + completeness + "（诊断上下文预算）");
        }
        if (omitted > 0) signals.add("EVIDENCE_INCOMPLETE: " + omitted + " 个采样因诊断上下文预算未发送");
        List<Map<String, Object>> ordered = new ArrayList<>();
        for (int i = 0; i < samples.size(); i++) if (rows.containsKey(i)) ordered.add(rows.get(i));
        return new BudgetedSamples(ordered, signals);
    }

    private static Map<String, Object> summary(JmeterProcessExecutor.Sample sample, String completeness) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("label", sample.label());
        row.put("success", sample.success());
        row.put("responseCode", sample.responseCode());
        row.put("elapsed", sample.elapsed());
        row.put("failure", sample.failure());
        if (sample.checks() != null) row.put("checks", sample.checks().stream().map(check -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", check.id()); view.put("kind", check.kind()); view.put("path", check.path()); view.put("result", check.result());
            String detail = check.detail() == null ? "" : check.detail();
            view.put("detail", detail.length() > 300 ? detail.substring(0, 300) + "…" : detail);
            return view;
        }).toList());
        row.put("evidenceCompleteness", completeness);
        return row;
    }

    /** Full evidence within the remaining budget; bodies are cut (response first) when the whole sample does not fit. */
    private static Map<String, Object> full(JmeterProcessExecutor.Sample sample, Map<String, Object> summary, int remaining) {
        var request = sample.request();
        var response = sample.response();
        var checks = sample.checks();
        boolean cut = false;
        for (int attempt = 0; attempt < 6; attempt++) {
            Map<String, Object> row = new LinkedHashMap<>(summary);
            row.put("request", request);
            row.put("response", response);
            if (checks != null) row.put("checks", checks);
            String completeness = captureCompleteness(sample);
            if (cut) completeness = worst(completeness, "TRUNCATED");
            row.put("evidenceCompleteness", completeness);
            int over = size(row) - size(summary) - remaining;
            if (over <= 0) return row;
            cut = true;
            if (response != null && response.body() != null && !response.body().isEmpty()) {
                response = withBody(response, shorten(response.body(), over));
            } else if (request != null && request.body() != null && !request.body().isEmpty()) {
                request = withBody(request, shorten(request.body(), over));
            } else if (checks != null) {
                checks = null;
            } else return null;
        }
        return null;
    }
    /** Removes about {@code over} serialized characters; escaped characters count several times in the gateway's JSON. */
    private static String shorten(String body, int over) {
        int serialized = size(body) - 2;
        if (serialized <= over + 64) return "";
        int keep = (int) ((long) body.length() * (serialized - over - 64) / serialized);
        if (keep > 0 && Character.isHighSurrogate(body.charAt(keep - 1))) keep--;
        return body.substring(0, Math.max(0, keep));
    }
    private static JmeterProcessExecutor.ResponseEvidence withBody(JmeterProcessExecutor.ResponseEvidence r, String body) {
        return new JmeterProcessExecutor.ResponseEvidence(r.status(), r.headers(), body.isEmpty() ? null : body, r.bodyEncoding(), r.contentType(),
                r.bodyBytes(), r.redacted(), true, r.captureStatus(), r.sha256());
    }
    private static JmeterProcessExecutor.RequestEvidence withBody(JmeterProcessExecutor.RequestEvidence r, String body) {
        return new JmeterProcessExecutor.RequestEvidence(r.method(), r.url(), r.headers(), body.isEmpty() ? null : body, r.bodyBytes(),
                r.redacted(), true, r.captureStatus(), r.contentType(), r.sha256());
    }

    /** How complete the captured evidence is, before any triage budget. A missing response because none arrived is complete. */
    static String captureCompleteness(JmeterProcessExecutor.Sample sample) {
        String result = "COMPLETE";
        boolean http = sample.label().startsWith("step:");
        if (http && (sample.request() == null || sample.response() == null)) return "UNAVAILABLE";
        if (!http && sample.checks() == null) return "UNAVAILABLE";
        if (http) {
            result = worst(result, bodyCompleteness(sample.request().captureStatus(), sample.request().truncated()));
            result = worst(result, bodyCompleteness(sample.response().captureStatus(), sample.response().truncated()));
        }
        if (sample.checks() != null) for (var check : sample.checks()) {
            if ("RUN_BUDGET_EXCEEDED".equals(check.valueCapture())) result = worst(result, "BUDGET_EXCLUDED");
            else if ("TRUNCATED".equals(check.valueCapture())) result = worst(result, "TRUNCATED");
        }
        return result;
    }
    private static String bodyCompleteness(String captureStatus, boolean truncated) {
        if ("TYPE_EXCLUDED".equals(captureStatus)) return "TYPE_EXCLUDED";
        if ("RUN_BUDGET_EXCEEDED".equals(captureStatus)) return "BUDGET_EXCLUDED";
        return truncated ? "TRUNCATED" : "COMPLETE";
    }
    private static String worst(String a, String b) {
        return COMPLETENESS_ORDER.indexOf(a) >= COMPLETENESS_ORDER.indexOf(b) ? a : b;
    }
    private static int size(Object value) { return GATEWAY_JSON.toJson(value).length(); }

    /** Step id from sample labels such as step:s1, verify:s1:a1 or complete:s1. */
    static String stepId(String label) {
        if (label == null) return null;
        String[] parts = label.split(":");
        return parts.length >= 2 && Set.of("step", "guard", "verify", "observe", "prepare", "complete", "dispatch").contains(parts[0]) ? parts[1] : null;
    }

    /** Steps whose outputs feed (transitively) the context inputs of the failed steps. */
    static Set<String> feedingSteps(TestIR ir, Set<String> failedSteps) {
        if (ir == null) return Set.of();
        List<Step> all = new ArrayList<>(ir.steps());
        if (ir.cleanup() != null) ir.cleanup().forEach(c -> all.add(c.call()));
        Map<String, Step> byId = new HashMap<>();
        Map<String, String> producers = new HashMap<>();
        for (Step step : all) {
            byId.put(step.id(), step);
            step.outputs().forEach(output -> producers.putIfAbsent(output.key(), step.id()));
        }
        Set<String> seen = new HashSet<>(failedSteps);
        Set<String> result = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>(failedSteps);
        while (!queue.isEmpty()) {
            Step step = byId.get(queue.poll());
            if (step == null) continue;
            step.inputs().values().forEach(binding -> {
                if (!"context".equals(binding.source())) return;
                String producer = producers.get(String.valueOf(binding.value()));
                if (producer != null && seen.add(producer)) { result.add(producer); queue.add(producer); }
            });
        }
        return result;
    }

    private static JmeterProcessExecutor.Result report(BusinessTestRun run) {
        if (run.reportJson == null || run.reportJson.isBlank()) return null;
        try {
            return GSON.fromJson(run.reportJson, JmeterProcessExecutor.Result.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 步骤与断言定义；输入只给出来源类型，不给字面值。 */
    static List<Map<String, Object>> steps(TestIR ir) {
        Map<String, Operation> operations = new HashMap<>();
        ir.operations().forEach(o -> operations.put(o.ref(), o));
        List<Step> all = new ArrayList<>(ir.steps());
        if (ir.cleanup() != null) ir.cleanup().forEach(c -> all.add(c.call()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Step step : all) {
            Operation operation = operations.get(step.operationRef());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", step.id());
            if (operation != null) {
                row.put("operation", Map.of("ref", operation.ref(), "method", operation.method(), "path", operation.path()));
            }
            Map<String, String> inputs = new TreeMap<>();
            step.inputs().forEach((k, b) -> inputs.put(k, "context".equals(b.source()) ? "context:" + b.value() : b.source()));
            row.put("inputs", inputs);
            row.put("outputs", step.outputs().stream().map(o -> Map.of("key", o.key(), "path", o.path(), "type", o.type())).toList());
            row.put("assertions", step.assertions().stream().map(RunTriageService::assertionView).toList());
            row.put("waitMillis", step.waitMillis());
            row.put("stateChecks", step.states().size());
            out.add(row);
        }
        return out;
    }

    private static Map<String, Object> assertionView(Assertion a) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", a.id());
        view.put("kind", a.kind());
        view.put("path", a.path());
        if (DatastoreChecks.KIND.equals(a.kind())) view.put("expected", "<datastore verification plan>");
        else if (ResponseSchemaChecks.KIND.equals(a.kind())) view.put("expected", a.expected() == null ? "<contract schema>" : "<explicit schema>");
        else {
            String expected = canonical(a.expected());
            view.put("expected", expected.length() > 300 ? expected.substring(0, 300) + "…" : expected);
        }
        return view;
    }

    private String evidence(TestIR ir) {
        if (ir.changeEvidenceRefs() == null || ir.changeEvidenceRefs().isEmpty()) return "";
        try {
            String json = canonical(knowledge.evidenceSnapshots(ir.changeEvidenceRefs()));
            return json.length() > MAX_EVIDENCE_CHARS ? json.substring(0, MAX_EVIDENCE_CHARS) + "…(truncated)" : json;
        } catch (RuntimeException e) {
            return "<evidence unavailable>";
        }
    }

    /** 规则信号：不依赖模型，直接展示给用户。 */
    static List<String> signals(BusinessTestRun run, JmeterProcessExecutor.Result report) {
        List<String> signals = new ArrayList<>();
        if (run.error != null) {
            if (run.error.startsWith("Execution infrastructure failure") || run.error.startsWith("JMeter")
                    || run.error.contains("queue")) signals.add("INFRASTRUCTURE: " + run.error);
            else signals.add("RUN_ERROR: " + run.error);
        }
        if (!"COMPLETED".equals(run.state)) signals.add("RUN_STATE: " + run.state);
        if (report == null) {
            signals.add("NO_REPORT: 运行没有可读的采样报告");
            return signals;
        }
        if (!report.executionComplete()) signals.add("INCOMPLETE: 必需的步骤没有全部执行");
        for (var sample : report.samples()) {
            if (sample.success()) continue;
            String code = sample.responseCode() == null ? "" : sample.responseCode();
            if (!code.matches("[1-5][0-9]{2}")) signals.add("NON_HTTP_STATUS: " + sample.label() + " → " + code);
            else if (code.startsWith("5")) signals.add("SERVER_ERROR: " + sample.label() + " → " + code);
            else if (sample.failure() != null && sample.failure().contains("| schema:")) signals.add("SCHEMA_VIOLATION: " + sample.label());
            if (signals.size() >= 30) break;
        }
        Set<String> failedSteps = new HashSet<>();
        report.samples().stream().filter(sample -> !sample.success()).map(sample -> stepId(sample.label())).filter(Objects::nonNull).forEach(failedSteps::add);
        report.samples().stream().filter(sample -> failedSteps.contains(stepId(sample.label())))
                .filter(sample -> sample.label().startsWith("step:") || sample.checks() != null)
                .filter(sample -> !"COMPLETE".equals(captureCompleteness(sample))).limit(10)
                .forEach(sample -> signals.add("EVIDENCE_INCOMPLETE: " + sample.label() + " → " + captureCompleteness(sample)));
        if (report.calls() != null) report.calls().stream().filter(c -> "BLOCKED".equals(c.status())).limit(10)
                .forEach(c -> signals.add("BLOCKED: " + c.callId()));
        if ("FAIL".equals(report.cleanupStatus())) signals.add("CLEANUP_FAILED: 清理步骤失败，后续运行可能受残留数据影响");
        return signals;
    }

    // ------------------------------------------------------------------ output validation

    static Triage parse(String content, TestIR ir) {
        require(content != null && !content.isBlank(), "空响应");
        String json = content.strip();
        if (json.startsWith("```")) {
            int first = json.indexOf('\n'), last = json.lastIndexOf("```");
            require(first > 0 && last > first, "无法解析围栏");
            json = json.substring(first + 1, last).strip();
        }
        require(json.length() <= 60_000, "输出过大");
        Triage t;
        try {
            t = read(json, Triage.class);
        } catch (com.google.gson.JsonParseException e) {
            throw new IllegalArgumentException("JSON 语法错误");
        }
        require(t != null && CATEGORIES.contains(t.category()), "category 无效");
        require(CONFIDENCE.contains(t.confidence()), "confidence 无效");
        require(t.summary() != null && !t.summary().isBlank() && t.summary().length() <= 1500, "summary 无效");
        List<FailedCheck> checks = t.failedChecks() == null ? List.of() : t.failedChecks();
        require(checks.size() <= 30, "failedChecks 过多");
        Map<String, Set<String>> assertionsByStep = new HashMap<>();
        List<Step> all = new ArrayList<>(ir.steps());
        if (ir.cleanup() != null) ir.cleanup().forEach(c -> all.add(c.call()));
        all.forEach(s -> assertionsByStep.put(s.id(), new HashSet<>(s.assertions().stream().map(Assertion::id).toList())));
        for (FailedCheck check : checks) {
            require(check != null && assertionsByStep.containsKey(check.stepId()), "failedChecks 引用了不存在的步骤");
            require(check.assertionId() == null || assertionsByStep.get(check.stepId()).contains(check.assertionId()),
                    "failedChecks 引用了不存在的断言");
            require(check.explanation() != null && check.explanation().length() <= 600, "explanation 无效");
        }
        List<String> evidence = boundedList(t.evidence(), 15, 400, "evidence");
        List<String> actions = boundedList(t.suggestedActions(), 8, 400, "suggestedActions");
        List<String> questions = boundedList(t.questions(), 8, 400, "questions");
        return new Triage(t.category(), t.confidence(), t.summary().strip(), List.copyOf(checks), evidence, actions, questions);
    }

    private static List<String> boundedList(List<String> values, int max, int maxChars, String field) {
        if (values == null) return List.of();
        require(values.size() <= max, field + " 过多");
        values.forEach(v -> require(v != null && v.length() <= maxChars, field + " 条目无效"));
        return List.copyOf(values);
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    private static String failureCode(RuntimeException e) {
        return e instanceof FlowFailure f && f.code != null ? f.code.name() : e.getClass().getSimpleName();
    }
}
