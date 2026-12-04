package io.yuan.octopus.review.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "agent_model")
public class AgentModel {

    @Id
    @Column(name = "name", length = 100)
    private String name;            // 模型唯一标识

    @Column(name = "provider", nullable = false, length = 50)
    private String provider;        // "claude" / "openai"

    /** API 报文格式：openai（兼容）/ claude；空则按 provider 推断（claude→claude，其余→openai）。 */
    @Column(name = "api_format", length = 20)
    private String apiFormat;

    /** 结构化输出：null（不启用）、json_object、json_schema；迁移脚本 20261028_agent_model_structured_output.sql。 */
    @Column(name = "structured_output", length = 20)
    private String structuredOutput;

    @Column(name = "model_id", nullable = false, length = 100)
    private String modelId;         // API model 参数

    @Column(name = "api_url", nullable = false, length = 500)
    private String apiUrl;

    @Column(name = "api_key", length = 500)
    private String apiKey;          // API Key

    @Column(name = "max_tokens")
    private Integer maxTokens = io.yuan.octopus.infra.common.ModelContextLimits.DEFAULT_MAX_OUTPUT_TOKENS;

    @Column(name = "context_window_tokens")
    private Integer contextWindowTokens;

    @Column(name = "temperature", columnDefinition = "DECIMAL(3,2)")
    private Double temperature = 0.3;

    @Column(name = "enabled")
    private boolean enabled = true;

    @Column(name = "weight")
    private int weight = 100;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() { createdAt = LocalDateTime.now(); updatedAt = LocalDateTime.now(); }
    @PreUpdate
    protected void onUpdate() { updatedAt = LocalDateTime.now(); }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }

    public String getApiFormat() { return apiFormat; }
    public void setApiFormat(String apiFormat) { this.apiFormat = apiFormat; }
    public String getStructuredOutput() { return structuredOutput; }
    public void setStructuredOutput(String structuredOutput) { this.structuredOutput = structuredOutput; }
    public String getModelId() { return modelId; }
    public void setModelId(String modelId) { this.modelId = modelId; }
    public String getApiUrl() { return apiUrl; }
    public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public Integer getMaxTokens() { return maxTokens; }
    public void setMaxTokens(Integer maxTokens) { this.maxTokens = maxTokens; }
    public Integer getContextWindowTokens() { return contextWindowTokens; }
    public void setContextWindowTokens(Integer contextWindowTokens) { this.contextWindowTokens = contextWindowTokens; }
    public Double getTemperature() { return temperature; }
    public void setTemperature(Double temperature) { this.temperature = temperature; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public int getWeight() { return weight; }
    public void setWeight(int weight) { this.weight = weight; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
