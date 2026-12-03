package io.yuan.octopus.review.service;

import com.google.gson.Gson;
import io.yuan.octopus.infra.memory.service.MemoryManager;
import io.yuan.octopus.review.dto.*;
import io.yuan.octopus.review.model.ModelConfig;
import io.yuan.octopus.review.model.ModelRegistry;
import io.yuan.octopus.review.parsing.RequirementParser;
import io.yuan.octopus.review.prompt.PromptManager;
import io.yuan.octopus.review.skill.Skill;
import io.yuan.octopus.review.skill.SkillContext;
import io.yuan.octopus.review.skill.SkillExecutor;
import io.yuan.octopus.review.skill.SkillRegistry;
import io.yuan.octopus.review.skill.SkillResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * Orchestrates the full review pipeline:
 * 1. Get project knowledge → 2. Get chain metadata → 3. Get source code
 * 4. Parse requirements → 5. Build prompt → 6. Call LLM
 * 7. Parse result → 8. Store findings → 9. Extract project patterns
 */
@Component
public class ReviewOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(ReviewOrchestrator.class);

    private final MemoryManager memoryManager;
    private final CodeRetrievalService codeRetrieval;
    private final RequirementParser requirementParser;
    private final PromptBuilder promptBuilder;
    private final LLMIntegrationService llmIntegration;
    private final ReviewResultParser reviewResultParser;
    private final ProjectPatternExtractor patternExtractor;
    private final SkillRegistry skillRegistry;
    private final SkillExecutor skillExecutor;
    private final PromptManager promptManager;
    private final ModelRegistry modelRegistry;
    private final Gson gson = new Gson();

    // In-memory session store for async mode
    private final ConcurrentHashMap<String, ReviewSessionStatus> sessionStore = new ConcurrentHashMap<>();

    public ReviewOrchestrator(MemoryManager memoryManager,
                              CodeRetrievalService codeRetrieval,
                              RequirementParser requirementParser,
                              PromptBuilder promptBuilder,
                              LLMIntegrationService llmIntegration,
                              ReviewResultParser reviewResultParser,
                              ProjectPatternExtractor patternExtractor,
                              SkillRegistry skillRegistry,
                              SkillExecutor skillExecutor,
                              PromptManager promptManager,
                              ModelRegistry modelRegistry) {
        this.memoryManager = memoryManager;
        this.codeRetrieval = codeRetrieval;
        this.requirementParser = requirementParser;
        this.promptBuilder = promptBuilder;
        this.llmIntegration = llmIntegration;
        this.reviewResultParser = reviewResultParser;
        this.patternExtractor = patternExtractor;
        this.skillRegistry = skillRegistry;
        this.skillExecutor = skillExecutor;
        this.promptManager = promptManager;
        this.modelRegistry = modelRegistry;
    }

    /**
     * Synchronous review — returns result directly.
     */
    public ReviewResponse review(ReviewRequest request) {
        return executeReview(request, null);
    }

    /** Summary stored for asynchronous reviews that a restart interrupted. They are never replayed automatically. */
    static final String INTERRUPTED = "审查服务重启，执行已中断；未自动重放，请重新发起代码审查";
    private static final java.util.Set<String> UNFINISHED = java.util.Set.of("PENDING", "IN_PROGRESS");
    /** Sessions created before this instance started belong to a process that no longer exists (single instance). */
    private final LocalDateTime startedAt = LocalDateTime.now();

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void failInterruptedReviews() {
        try {
            int interrupted = memoryManager.failInterruptedSessions(INTERRUPTED, startedAt);
            if (interrupted > 0) log.warn("Marked {} interrupted asynchronous review session(s) as FAILED", interrupted);
        } catch (RuntimeException e) {
            log.warn("Unable to mark interrupted review sessions: {}", e.getMessage());
        }
    }

    /**
     * Async review — returns a pending session ID immediately. A requestId makes the submission idempotent: the same
     * request returns the same session, enforced by the session's primary key rather than a JVM lock.
     */
    public String startAsync(ReviewRequest request) {
        String sessionId = request.getRequestId()==null ? "rev_"+UUID.randomUUID() :
                "rev_agent_"+UUID.nameUUIDFromBytes(gson.toJson(request).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        // Reserve the in-memory status first, so a status query never sees this PENDING row as interrupted.
        ReviewSessionStatus status = new ReviewSessionStatus(sessionId, "PENDING", null, null);
        if (sessionStore.putIfAbsent(sessionId, status) != null) return sessionId;
        boolean created;
        try {
            // Persist before starting so a lost acknowledgement or restart cannot duplicate the review.
            created = memoryManager.createSessionIfAbsent(sessionId, String.valueOf(request.getProjectId()), request.getClassName(),
                    request.getMethodName(), request.getStrategy(), request.getModelName(), "代码审查已排队", "PENDING",
                    request.getCommitId(), request.getTag());
        } catch (RuntimeException duplicate) {
            sessionStore.remove(sessionId, status);
            if (memoryManager.getSessionById(sessionId).isPresent()) return sessionId;
            throw duplicate;
        }
        if (!created) {
            sessionStore.remove(sessionId, status);
            return sessionId;
        }
        CompletableFuture.runAsync(() -> {
            try {
                status.status = "IN_PROGRESS";
                memoryManager.transitionSession(sessionId, java.util.Set.of("PENDING"), "IN_PROGRESS", null);
                status.response = executeReview(request, sessionId);
                status.status = "COMPLETED";
            } catch (Exception e) {
                status.error = e.getMessage()==null ? "审查执行失败" : e.getMessage();
                status.status = "FAILED";
                try { recordAsync(request,sessionId,"FAILED",status.error); } catch(Exception saveError) { log.error("Unable to save failed review",saveError); }
                log.error("Async review failed: {}", e.getMessage());
            }
        });
        return sessionId;
    }
    private void recordAsync(ReviewRequest request,String id,String state,String summary) {
        memoryManager.recordSession(id,String.valueOf(request.getProjectId()),request.getClassName(),request.getMethodName(),
                request.getStrategy(),null,null,null,request.getModelName(),0,0,0,0,summary,state,request.getCommitId(),request.getTag());
    }

    /**
     * Get async review session status. A stored PENDING / IN_PROGRESS session that this instance is not running was
     * interrupted; it is written back as FAILED so history and later queries agree.
     */
    public ReviewSessionStatus getSessionStatus(String sessionId) {
        ReviewSessionStatus status = sessionStore.get(sessionId);
        if (status == null) {
            var stored=memoryManager.getSessionById(sessionId).orElseThrow(()->new NoSuchElementException("Session not found: " + sessionId));
            if ("COMPLETED".equals(stored.getStatus()) && stored.getFullReport()!=null)
                return new ReviewSessionStatus(sessionId,"COMPLETED",gson.fromJson(stored.getFullReport(),ReviewResponse.class),null);
            if (UNFINISHED.contains(stored.getStatus())) {
                try { memoryManager.transitionSession(sessionId, UNFINISHED, "FAILED", INTERRUPTED); }
                catch (RuntimeException e) { log.warn("Unable to record interrupted review {}: {}", sessionId, e.getMessage()); }
                return new ReviewSessionStatus(sessionId,"FAILED",null,INTERRUPTED);
            }
            return new ReviewSessionStatus(sessionId,"FAILED",null,"FAILED".equals(stored.getStatus()) ? stored.getSummary() : INTERRUPTED);
        }
        return status;
    }

    /**
     * Preview the review — assembles prompt and returns metadata without calling LLM.
     */
    public ReviewPreview preview(ReviewRequest request) {
        String pid = String.valueOf(request.getProjectId());
        ReviewMode reviewMode = ReviewMode.infer(request);
        Skill skill = skillRegistry.resolve(request.getSkillId());
        log.info("Preview for {}.{} using skill '{}' in {} mode",
                request.getClassName(), request.getMethodName(), skill.getId(), reviewMode);

        // 1. Project knowledge
        String projectContext = memoryManager.buildProjectContext(pid, request.getClassName());
        if(request.getReviewFocus()!=null && !request.getReviewFocus().isBlank()) projectContext += "\n用户指定的审查目标和参考资料（不代表源码事实）：\n" + request.getReviewFocus();

        // 2. Chain metadata
        Map<String, Object> chainMetadata = codeRetrieval.getChainMetadata(
                request.getProjectId(), request.getClassName(), request.getMethodName(), request.getStrategy(),
                request.getBranch(), request.getCommitId());

        // 3. Source code
        Map<String, String> sourceCode = codeRetrieval.getSourceCode(
                request.getProjectId(), request.getClassName(), request.getMethodName(), request.getStrategy(),
                request.getBranch(), request.getCommitId());

        if (sourceCode == null || sourceCode.isEmpty()) throw new IllegalArgumentException("选定版本的审查入口未取得源码，请先生成代码索引并核对类与方法");

        // 4. Parse requirements
        List<RequirementItem> requirements = requirementParser.parse(request);

        // 5. Build prompt
        String systemPrompt = promptBuilder.getSystemPrompt(skill);
        String userPrompt = promptBuilder.build(skill, projectContext, chainMetadata, requirements,
                sourceCode, reviewMode, request.getDiffContext());

        // Estimate tokens (rough: ~4 chars per token)
        int estimatedTokens = (systemPrompt.length() + userPrompt.length()) / 4;

        return new ReviewPreview(
                skill.getId(),
                skill.getName(),
                resolveLLMConfig(request).getProvider(),
                sourceCode.size(),
                chainMetadata.get("totalSignatures") instanceof Number n ? n.intValue() : 0,
                estimatedTokens,
                systemPrompt.length() + userPrompt.length(),
                systemPrompt.substring(0, Math.min(200, systemPrompt.length()))
        );
    }

    /**
     * Validate whether a review can be executed for the given request.
     */
    public ReviewValidation validate(ReviewRequest request) {
        List<String> warnings = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        // Check Skill
        Skill skill = skillRegistry.resolve(request.getSkillId());
        if (skill == null) {
            errors.add("No skill available. Create one in Agent Config first.");
            return new ReviewValidation(false, errors, warnings);
        }

        // Validation and execution must resolve the same selected configuration.
        try {
            LLMConfig config = resolveLLMConfig(request);
            warnings.add("Using " + config.getModel() + " via " + config.getProvider());
        } catch (IllegalArgumentException e) {
            errors.add(e.getMessage());
        }

        // Check requirements / review mode
        ReviewMode reviewMode = ReviewMode.infer(request);
        if ((request.getRequirements() == null || request.getRequirements().isEmpty())
                && (request.getDocPath() == null || request.getDocPath().isBlank())) {
            warnings.add("No requirements provided; review will run in RISK_BASED mode and only report evidence-backed chain risks.");
        }
        if (reviewMode == ReviewMode.RISK_BASED
                && ((request.getRequirements() != null && !request.getRequirements().isEmpty())
                || (request.getDocPath() != null && !request.getDocPath().isBlank()))) {
            warnings.add("reviewMode=RISK_BASED ignores requirement coverage checks even though requirement input is present.");
        }

        // Check entry
        if (request.getClassName() == null || request.getMethodName() == null) {
            errors.add("className and methodName are required.");
        }

        return new ReviewValidation(errors.isEmpty(), errors, warnings);
    }

    // ── Internal execution ──

    private ReviewResponse executeReview(ReviewRequest request, String sessionId) {
        if (sessionId == null) {
            sessionId = "rev_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                    + "_" + UUID.randomUUID().toString().substring(0, 8);
        }

        String pid = String.valueOf(request.getProjectId());
        ReviewMode reviewMode = ReviewMode.infer(request);
        long start = System.currentTimeMillis();

        // 1. Project knowledge
        String projectContext = memoryManager.buildProjectContext(pid, request.getClassName());
        if(request.getReviewFocus()!=null && !request.getReviewFocus().isBlank()) projectContext += "\n用户指定的审查目标和参考资料（不代表源码事实）：\n" + request.getReviewFocus();

        // 2. Chain metadata (version-aware: pass branch + commitId)
        log.info("[{}] Getting chain metadata for {}.{}", sessionId, request.getClassName(), request.getMethodName());
        Map<String, Object> chainMetadata = codeRetrieval.getChainMetadata(
                request.getProjectId(), request.getClassName(), request.getMethodName(), request.getStrategy(),
                request.getBranch(), request.getCommitId());

        // 3. Source code (version-aware: pass branch + commitId)
        log.info("[{}] Getting source code...", sessionId);
        Map<String, String> sourceCode = codeRetrieval.getSourceCode(
                request.getProjectId(), request.getClassName(), request.getMethodName(), request.getStrategy(),
                request.getBranch(), request.getCommitId());

        if (sourceCode == null || sourceCode.isEmpty()) throw new IllegalArgumentException("选定版本的审查入口未取得源码，请先生成代码索引并核对类与方法");

        // 4. Parse requirements
        List<RequirementItem> requirements = requirementParser.parse(request);

        // 5. Delegate prompt + LLM + parsing to SkillExecutor
        Skill skill = skillRegistry.resolve(request.getSkillId());
        log.info("[{}] Executing skill '{}' in {} mode ({} requirements, {} source classes)...",
                sessionId, skill.getId(), reviewMode, requirements.size(), sourceCode.size());

        LLMConfig llmConfig = resolveLLMConfig(request);

        SkillContext skillContext = new SkillContext(
                pid, request.getClassName(), request.getMethodName(),
                request.getStrategy(), requirements,
                projectContext, chainMetadata, sourceCode, llmConfig, reviewMode);
        skillContext.setDiffContext(request.getDiffContext());

        SkillResult skillResult = skillExecutor.execute(skill, skillContext);
        if (!skillResult.success()) {
            throw new RuntimeException("Skill execution failed: " + skillResult.errorMessage());
        }

        // 7. Extract ReviewResponse from SkillResult
        ReviewResponse reviewResponse = skillResult.reviewResponse();
        if (reviewResponse == null) {
            throw new RuntimeException("Skill returned no review response");
        }
        reviewResponse.setSessionId(sessionId);
        reviewResponse.setReviewMode(reviewMode);

        long elapsed = System.currentTimeMillis() - start;
        reviewResponse.setInvolvedClasses(sourceCode.size());
        reviewResponse.setTotalMethods(
                chainMetadata.get("totalSignatures") instanceof Number n ? n.intValue() : 0);

        // Build LLMResponse info for session recording
        int promptTokens = skillResult.promptTokens();
        int completionTokens = skillResult.completionTokens();
        String modelUsed = llmConfig.getProvider() + "/" + llmConfig.getModel();

        // 8. Store findings
        log.info("[{}] Storing findings...", sessionId);
        String chainClassesJson = gson.toJson(chainMetadata.get("involvedClasses"));
        String reportJson = gson.toJson(reviewResponse);
        String requirementsJson = gson.toJson(requirements);

        memoryManager.recordSession(sessionId, pid,
                request.getClassName(), request.getMethodName(),
                request.getStrategy(), requirementsJson, chainClassesJson,
                reportJson, modelUsed,
                promptTokens, completionTokens,
                promptTokens + completionTokens,
                (int) elapsed, reviewResponse.getSummary() != null
                        ? reviewResponse.getSummary().getPassed() + "/" + reviewResponse.getSummary().getTotalRequirements() + " passed"
                        : "",
                "COMPLETED",
                request.getCommitId(), request.getTag());

        // Store individual findings
        if (reviewResponse.getRequirementChecks() != null) {
            for (RequirementCheck check : reviewResponse.getRequirementChecks()) {
                memoryManager.recordFinding(pid, request.getClassName(), request.getMethodName(),
                        sessionId, check.getRequirementId(), check.getRequirementTitle(),
                        check.isPassed(), "INFO", "CONVENTION",
                        check.getDetail(), check.getSuggestion(),
                        gson.toJson(check.getCodeReferences()));
            }
        }
        if (reviewResponse.getIssues() != null) {
            for (CodeIssue issue : reviewResponse.getIssues()) {
                memoryManager.recordFinding(pid, request.getClassName(), request.getMethodName(),
                        sessionId, null, null, null,
                        issue.getSeverity(), issue.getCategory(),
                        issue.getDescription(), issue.getSuggestion(),
                        gson.toJson(issue.getCodeReferences()));
            }
        }

        // 9. Extract project patterns (async)
        String finalSessionId = sessionId;
        CompletableFuture.runAsync(() -> {
            try {
                patternExtractor.extract(pid, sourceCode, reviewResponse, llmConfig);
            } catch (Exception e) {
                log.warn("[{}] Pattern extraction failed: {}", finalSessionId, e.getMessage());
            }
        });

        log.info("[{}] Review complete in {}ms ({}+{} tokens)",
                sessionId, elapsed, promptTokens, completionTokens);
        return reviewResponse;
    }

    // ── Resolve LLM config from DB ──

    private LLMConfig resolveLLMConfig(ReviewRequest request) {
        // Connection identity and credentials always come from the server-side registry.
        LLMConfig overrides = request.getLlmConfig();
        LLMConfig config = new LLMConfig();

        // Resolve model from DB by modelName
        ModelConfig modelConfig = null;
        if (request.getModelName() != null && !request.getModelName().isBlank()) {
            modelConfig = modelRegistry.get(request.getModelName());
            if (modelConfig == null) {
                throw new IllegalArgumentException("所选模型配置不存在：" + request.getModelName());
            }
            if (!modelConfig.isEnabled()) {
                throw new IllegalArgumentException("所选模型配置已禁用：" + request.getModelName());
            }
        }

        // Last resort: any enabled model
        if (modelConfig == null) {
            for (ModelConfig mc : modelRegistry.getAllConfigs().values()) {
                if (mc.isEnabled()) { modelConfig = mc; break; }
            }
        }

        if (modelConfig == null) {
            throw new IllegalArgumentException("没有可用的模型配置，请在 Agent 配置 > 模型管理 中添加模型");
        }

        // Populate config from DB model
        config.setProvider(modelConfig.getProvider());
        config.setApiFormat(modelConfig.getApiFormat());
        config.setModel(modelConfig.getModelId());
        config.setApiKey(modelConfig.getApiKey());
        config.setApiUrl(modelConfig.getApiUrl());
        // A model's configured capacity is not the output budget for one review.
        int outputBudget = overrides != null && overrides.getMaxTokens() != null && overrides.getMaxTokens() > 0
                ? overrides.getMaxTokens() : 16000;
        config.setMaxTokens(modelConfig.getMaxTokens() != null && modelConfig.getMaxTokens() > 0
                ? Math.min(outputBudget, modelConfig.getMaxTokens()) : outputBudget);
        config.setTemperature(overrides != null && overrides.getTemperature() != null
                ? overrides.getTemperature() : modelConfig.getTemperature());
        if (overrides != null && overrides.getRequestTimeoutSeconds() != null) {
            config.setRequestTimeoutSeconds(overrides.getRequestTimeoutSeconds());
        }
        if (config.getApiKey() == null || config.getApiKey().isBlank()) {
            throw new IllegalArgumentException("所选模型配置未设置 API Key：" + modelConfig.getName());
        }

        log.info("Resolved model: {} (provider={}, modelId={})", modelConfig.getName(), modelConfig.getProvider(), modelConfig.getModelId());
        return config;
    }

    // ── Preview data (assembled prompt info, no LLM call) ──

    public record ReviewPreview(
            String skillId,
            String skillName,
            String provider,
            int classCount,
            int methodCount,
            int estimatedTokens,
            int totalChars,
            String systemPromptPreview
    ) {}

    // ── Validation result ──

    public record ReviewValidation(
            boolean valid,
            List<String> errors,
            List<String> warnings
    ) {}

    // ── Session status (for async mode) ──

    public static class ReviewSessionStatus {
        private final String sessionId;
        private volatile String status;
        private volatile ReviewResponse response;
        private volatile String error;

        public ReviewSessionStatus(String sessionId, String status,
                                    ReviewResponse response, String error) {
            this.sessionId = sessionId;
            this.status = status;
            this.response = response;
            this.error = error;
        }

        public String getSessionId() { return sessionId; }
        public String getStatus() { return status; }
        public ReviewResponse getResponse() { return response; }
        public String getError() { return error; }
    }
}
