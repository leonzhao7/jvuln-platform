package com.jvuln.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LlmTokenUsageTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsResponsesUsageFromCompletedEvent() throws Exception {
        LlmTokenUsage usage = new LlmTokenUsage(LlmEndpoint.RESPONSES);
        usage.update(mapper.readTree("{\"type\":\"response.created\",\"response\":{\"usage\":null}}"));
        assertNull(usage.requestTokens());
        usage.update(mapper.readTree("{\"type\":\"response.completed\",\"response\":{\"usage\":{"
                + "\"input_tokens\":120,\"output_tokens\":17,\"input_tokens_details\":{\"cached_tokens\":80}}}}"));

        assertEquals(120, usage.requestTokens());
        assertEquals(17, usage.responseTokens());
        assertEquals(80, usage.cachedTokens());
    }

    @Test
    void mergesMessagesUsageAcrossEventsWithoutAddingCumulativeOutputCounts() throws Exception {
        LlmTokenUsage usage = new LlmTokenUsage(LlmEndpoint.MESSAGES);
        usage.update(mapper.readTree("{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,"
                + "\"cache_creation_input_tokens\":20,\"cache_read_input_tokens\":80,\"output_tokens\":1}}}"));
        usage.update(mapper.readTree("{\"type\":\"message_delta\",\"usage\":{\"output_tokens\":7}}"));
        usage.update(mapper.readTree("{\"type\":\"message_delta\",\"usage\":{\"output_tokens\":12}}"));

        assertEquals(110, usage.requestTokens());
        assertEquals(12, usage.responseTokens());
        assertEquals(80, usage.cachedTokens());
    }

    @Test
    void readsDeepSeekCacheHitsWhenPromptDetailsAreAbsent() throws Exception {
        LlmTokenUsage usage = new LlmTokenUsage(LlmEndpoint.CHAT_COMPLETIONS);
        usage.update(mapper.readTree("{\"usage\":{\"prompt_tokens\":30,\"completion_tokens\":5,"
                + "\"prompt_cache_hit_tokens\":16}}"));
        usage.update(mapper.readTree("{\"usage\":null}"));

        assertEquals(30, usage.requestTokens());
        assertEquals(5, usage.responseTokens());
        assertEquals(16, usage.cachedTokens());
    }
}
