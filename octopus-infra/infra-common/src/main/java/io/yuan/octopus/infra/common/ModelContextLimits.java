package io.yuan.octopus.infra.common;

/** Token budgets shared by context builders and the model gateway. Estimates are not tokenizer usage. */
public final class ModelContextLimits {
    public static final int DEFAULT_CONTEXT_WINDOW_TOKENS = 256_000;
    public static final int MIN_CONTEXT_WINDOW_TOKENS = 8_192;
    public static final int MAX_CONTEXT_WINDOW_TOKENS = 16_000_000;
    public static final int DEFAULT_MAX_OUTPUT_TOKENS = 16_384;
    /** Explicit legacy diagnostic character caps remain optional, separate from model capacity. */
    public static final int DEFAULT_TRIAGE_CONTEXT_CHARS = 0;
    public static final int MIN_TRIAGE_CONTEXT_CHARS = 20_000;
    public static final int MAX_TRIAGE_CONTEXT_CHARS = MAX_CONTEXT_WINDOW_TOKENS * 3;

    public record Budget(int contextWindowTokens, int outputTokens, int reservedTokens, int inputTokens) {}

    public static int window(Integer configured) {
        int value=configured==null?DEFAULT_CONTEXT_WINDOW_TOKENS:configured;
        if(value<MIN_CONTEXT_WINDOW_TOKENS || value>MAX_CONTEXT_WINDOW_TOKENS)
            throw new IllegalArgumentException("上下文窗口须为 8192–16000000 tokens");
        return value;
    }
    public static Budget budget(Integer contextWindowTokens,Integer maxOutputTokens) {
        int window=window(contextWindowTokens);
        int output=maxOutputTokens==null?Math.min(DEFAULT_MAX_OUTPUT_TOKENS,window/4):maxOutputTokens;
        // Leave room for system instructions, output schemas, framing and estimation error.
        int reserve=Math.max(2048,window/10);
        if(output<1 || (long)output+reserve+1024>window)
            throw new IllegalArgumentException("最大输出须为正整数，并为输入和提示词预留足够的上下文空间");
        return new Budget(window,output,reserve,window-output-reserve);
    }
    public static int defaultInputTokens() { return budget(null,null).inputTokens(); }
    public static int inputTokens(int configured) { return configured>0?configured:defaultInputTokens(); }
    public static int estimateJsonTokens(Object value) { return estimateTokens(new com.google.gson.Gson().toJson(value)); }
    /** Conservative multilingual estimate, shared so builders and gateway use the same units. */
    public static int estimateTokens(String value) {
        if(value==null)return 0;
        long ascii=0,other=0;
        for(int i=0;i<value.length();) {int cp=value.codePointAt(i);i+=Character.charCount(cp);if(cp<128)ascii++;else other+=2;}
        return (int)Math.min(Integer.MAX_VALUE,(ascii+2)/3+other);
    }
    private ModelContextLimits() {}
}
