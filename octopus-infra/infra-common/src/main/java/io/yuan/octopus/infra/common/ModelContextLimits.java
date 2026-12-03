package io.yuan.octopus.infra.common;

/** Model input limits shared by the services that build a context and the gateway that enforces it. */
public final class ModelContextLimits {
    /** The review-agent gateway rejects a serialized context longer than this (characters, default Gson escaping). */
    public static final int MAX_PROMPT_CHARS = 240_000;
    /** Default run-triage context budget, leaving room for request fields around the context. */
    public static final int DEFAULT_TRIAGE_CONTEXT_CHARS = 200_000;
    public static final int MIN_TRIAGE_CONTEXT_CHARS = 20_000;
    public static final int MAX_TRIAGE_CONTEXT_CHARS = MAX_PROMPT_CHARS - 10_000;
    private ModelContextLimits() {}
}
