package com.jvuln.llm;

import com.fasterxml.jackson.databind.JsonNode;

/** Merges provider usage snapshots for one HTTP attempt, including split SSE updates. */
final class LlmTokenUsage {

    private final LlmEndpoint endpoint;
    private Integer inputTokens;
    private Integer outputTokens;
    private Integer cachedTokens;
    private Integer cacheWriteTokens;

    LlmTokenUsage(LlmEndpoint endpoint) {
        this.endpoint = endpoint;
    }

    void update(JsonNode response) {
        JsonNode usage = response.path("usage");
        if (endpoint == LlmEndpoint.CHAT_COMPLETIONS) {
            inputTokens = count(usage.path("prompt_tokens"), inputTokens);
            outputTokens = count(usage.path("completion_tokens"), outputTokens);
            cachedTokens = count(usage.path("prompt_tokens_details").path("cached_tokens"),
                    count(usage.path("prompt_cache_hit_tokens"), cachedTokens));
            return;
        }
        if (endpoint == LlmEndpoint.RESPONSES) {
            usage = unwrapUsage(response.path("response"), usage);
            cachedTokens = count(usage.path("input_tokens_details").path("cached_tokens"), cachedTokens);
        } else {
            usage = unwrapUsage(response.path("message"), usage);
            cachedTokens = count(usage.path("cache_read_input_tokens"), cachedTokens);
            cacheWriteTokens = count(usage.path("cache_creation_input_tokens"), cacheWriteTokens);
        }
        inputTokens = count(usage.path("input_tokens"), inputTokens);
        outputTokens = count(usage.path("output_tokens"), outputTokens);
    }

    Integer requestTokens() {
        if (inputTokens == null || endpoint != LlmEndpoint.MESSAGES) return inputTokens;
        // Anthropic reports uncached, cache write, and cache read input separately.
        long total = (long) inputTokens + orZero(cacheWriteTokens) + orZero(cachedTokens);
        return total <= Integer.MAX_VALUE ? (int) total : null;
    }

    Integer responseTokens() { return outputTokens; }
    Integer cachedTokens() { return cachedTokens; }

    private static JsonNode unwrapUsage(JsonNode wrapper, JsonNode fallback) {
        JsonNode usage = wrapper.path("usage");
        return usage.isObject() ? usage : fallback;
    }

    private static Integer count(JsonNode value, Integer previous) {
        if (value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 0) {
            return value.intValue();
        }
        return previous;
    }

    private static int orZero(Integer value) {
        return value == null ? 0 : value;
    }
}
