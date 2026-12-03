package io.yuan.octopus.review.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public class ReviewRequest {

    @NotNull
    private Long projectId;

    @NotBlank
    private String className;

    @NotBlank
    private String methodName;

    @jakarta.validation.constraints.Pattern(regexp="[a-zA-Z0-9_-]{1,100}")
    private String requestId;
    @jakarta.validation.constraints.Size(max=100000)
    private String reviewFocus;
    public String getRequestId() { return requestId; }
    public void setRequestId(String value) { requestId=value; }
    public String getReviewFocus() { return reviewFocus; }
    public void setReviewFocus(String value) { reviewFocus=value; }

    private String strategy = "BFS";

    private List<RequirementItem> requirements;

    private String docPath;

    private String mode = "SYNC";   // SYNC / ASYNC

    private String webhookUrl;

    private String skillId;         // 使用的 Skill ID，为空则用 default

    private String modelName;       // 使用的模型名称，从 ModelRegistry 中加载完整配置

    private String branch;          // Git 分支名（可选）

    private String commitId;       // 分析时的 commit hash

    private String tag;             // Git tag（可选）

    /** 链路版本对比摘要（来自 entry-chain-diff），注入 prompt 的 Diff Context 供评审引用。 */
    private String diffContext;

    private ReviewMode reviewMode;  // REQUIREMENT_AWARE / RISK_BASED；为空时按是否有需求自动推导

    private LLMConfig llmConfig;

    // ── Getters & Setters ──

    public Long getProjectId() { return projectId; }
    public void setProjectId(Long projectId) { this.projectId = projectId; }

    public String getClassName() { return className; }
    public void setClassName(String className) { this.className = className; }

    public String getMethodName() { return methodName; }
    public void setMethodName(String methodName) { this.methodName = methodName; }

    public String getStrategy() { return strategy; }
    public void setStrategy(String strategy) { this.strategy = strategy; }

    public List<RequirementItem> getRequirements() { return requirements; }
    public void setRequirements(List<RequirementItem> requirements) { this.requirements = requirements; }

    public String getDocPath() { return docPath; }
    public void setDocPath(String docPath) { this.docPath = docPath; }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }

    public String getWebhookUrl() { return webhookUrl; }
    public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }

    public LLMConfig getLlmConfig() { return llmConfig; }
    public void setLlmConfig(LLMConfig llmConfig) { this.llmConfig = llmConfig; }

    public String getSkillId() { return skillId; }
    public void setSkillId(String skillId) { this.skillId = skillId; }

    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }

    public String getBranch() { return branch; }
    public void setBranch(String branch) { this.branch = branch; }

    public String getCommitId() { return commitId; }
    public void setCommitId(String commitId) { this.commitId = commitId; }

    public String getTag() { return tag; }
    public void setTag(String tag) { this.tag = tag; }

    public String getDiffContext() { return diffContext; }
    public void setDiffContext(String diffContext) { this.diffContext = diffContext; }

    public ReviewMode getReviewMode() { return reviewMode; }
    public void setReviewMode(ReviewMode reviewMode) { this.reviewMode = reviewMode; }
}
