package com.jvuln.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.impl.OpenAiCompatClient;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.util.RequestLogContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LlmJsonCompletionTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private CallerTestServer server;

    @BeforeEach
    void setUp() throws Exception { server = new CallerTestServer(); }

    @AfterEach
    void tearDown() {
        server.close();
        Thread.interrupted();
        LlmConversationContext.clear();
    }

    @ParameterizedTest
    @EnumSource(LlmEndpoint.class)
    void recoversUnrequestedToolsWithTheirResultsAndPreservesEvidence(LlmEndpoint endpoint) throws Exception {
        server.enqueueJson(response(endpoint, true));
        server.enqueueJson(response(endpoint, false));
        List<String> progress = new ArrayList<>();
        LlmRequest request = request();
        LlmResponse answer;
        try (RequestLogContext.Scope ignored = RequestLogContext.bind(progress::add)) {
            answer = client(endpoint).chat(request);
        }

        assertEquals("{\"analysis\":\"complete\"}", answer.getContent());
        assertFalse(answer.hasToolUse());
        assertEquals(2, server.getRequestCount());
        assertEquals(1, request.getMessages().size());
        JsonNode body = mapper.readTree(server.getLastBody());
        String choice = endpoint == LlmEndpoint.MESSAGES
                ? body.path("tool_choice").path("type").asText() : body.path("tool_choice").asText();
        assertEquals("none", choice);
        assertFalse(body.has("tools"));
        String payload = body.toString();
        assertTrue(payload.contains("CVE-2021-25641 evidence"));
        assertTrue(payload.contains("call-read"));
        assertTrue(payload.contains("Tool unavailable. No action was executed."));
        assertTrue(payload.contains("No tools are available"));
        assertTrue(progress.stream().anyMatch(value -> value.contains("retrying JSON completion once")));
    }

    @Test
    void repeatedToolCallsStopAfterOneCorrection() {
        server.enqueueJson(response(LlmEndpoint.CHAT_COMPLETIONS, true));
        server.enqueueJson(response(LlmEndpoint.CHAT_COMPLETIONS, true));
        LlmResponse answer = client(LlmEndpoint.CHAT_COMPLETIONS).chat(request());
        assertTrue(answer.hasToolUse());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void completedJsonDoesNotTriggerAnotherRequest() {
        server.enqueueJson(response(LlmEndpoint.CHAT_COMPLETIONS, false));
        assertFalse(client(LlmEndpoint.CHAT_COMPLETIONS).chat(request()).hasToolUse());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void toolEnabledAgentsKeepTheirToolCallsForTheAgentLoop() throws Exception {
        server.enqueueJson(response(LlmEndpoint.CHAT_COMPLETIONS, true));
        LlmRequest agent = LlmRequest.agent(LlmPromptStage.ARTIFACT_GENERATION, "generate files",
                request().getMessages(), Collections.singletonList(
                        new LlmRequest.ToolDef("read", "Read file", Collections.emptyMap())));
        assertTrue(client(LlmEndpoint.CHAT_COMPLETIONS).chat(agent).hasToolUse());
        assertEquals(1, server.getRequestCount());
        assertEquals("auto", mapper.readTree(server.getLastBody()).path("tool_choice").asText());
    }

    private LlmRequest request() {
        return LlmRequest.reasoning(LlmPromptStage.REASONING, "Return analysis JSON",
                "CVE-2021-25641 evidence: patch diff and source metadata /tmp/removed-source");
    }

    private OpenAiCompatClient client(LlmEndpoint endpoint) {
        LlmConfigProvider.ActiveConfig config = new LlmConfigProvider.ActiveConfig(
                server.getBaseUrl(), "", "test-model", endpoint.getPath());
        return new OpenAiCompatClient(() -> config,
                new LlmCallerFactory(new LlmAuditLogger(), HttpUtil.defaults()), mapper,
                new PromptManager(new DefaultResourceLoader()), "unused", "", "unused", endpoint.getPath());
    }

    private String response(LlmEndpoint endpoint, boolean tool) {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", "test-model");
        String content = "{\"analysis\":\"complete\"}";
        if (endpoint == LlmEndpoint.CHAT_COMPLETIONS) {
            ObjectNode choice = root.putArray("choices").addObject();
            choice.put("finish_reason", tool ? "tool_calls" : "stop");
            ObjectNode message = choice.putObject("message");
            message.put("role", "assistant");
            if (tool) {
                message.putNull("content");
                ObjectNode call = message.putArray("tool_calls").addObject();
                call.put("id", "call-read");
                call.put("type", "function");
                call.putObject("function").put("name", "read").put("arguments", "{\"path\":\"/tmp/removed-source\"}");
            } else message.put("content", content);
        } else if (endpoint == LlmEndpoint.RESPONSES) {
            root.put("status", "completed");
            ObjectNode item = root.putArray("output").addObject();
            if (tool) {
                item.put("type", "function_call").put("call_id", "call-read").put("name", "read")
                        .put("arguments", "{\"path\":\"/tmp/removed-source\"}");
            } else {
                item.put("type", "message").put("role", "assistant");
                item.putArray("content").addObject().put("type", "output_text").put("text", content);
            }
        } else {
            root.put("stop_reason", tool ? "tool_use" : "end_turn");
            ObjectNode item = root.putArray("content").addObject();
            if (tool) {
                item.put("type", "tool_use").put("id", "call-read").put("name", "read");
                item.putObject("input").put("path", "/tmp/removed-source");
            } else item.put("type", "text").put("text", content);
        }
        return root.toString();
    }
}
