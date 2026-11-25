package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmEndpoint;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptContext;
import com.jvuln.llm.PromptManager;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.impl.OpenAiCompatClient;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.util.Utf8Text;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.util.StreamUtils;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OptChatProtocolIntegrationTest {
    private static final String A = "CVE-2026-1001";
    private static final String B = "CVE-2026-1002";
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private WorkspaceManager workspace;
    private OptChatService service;

    @BeforeEach
    void setUp() throws Exception {
        workspace = new WorkspaceManager(directory.toString(), mapper);
        service = service();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void close() {
        LlmConversationContext.clear();
        service.close();
        server.stop(0);
    }

    @ParameterizedTest
    @EnumSource(LlmEndpoint.class)
    void automaticallyInjectsPersistedHistoryOnlyForTheBoundCveAndPreservesProtocolOptions(LlmEndpoint endpoint) throws Exception {
        OpenAiCompatClient client = client(endpoint);
        LlmRequest original = LlmRequest.reasoning(LlmPromptStage.REASONING, "first task", "alpha evidence");
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            LlmResponse first = client.chat(original);
            assertEquals("answer-1", first.getContent());
            assertEquals(7, first.getPromptTokens());
            assertEquals(3, first.getCompletionTokens());
            assertFalse(requests.get(0).toString().contains("Archived LLM context"));
            assertTrue(Files.size(workspace.getCvePath(A).resolve("optchat/log.jsonl")) > 0);
            client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "second task", "beta evidence"));
        }
        String second = requests.get(1).toString();
        assertTrue(second.contains(A));
        assertTrue(second.contains("alpha evidence"));
        assertTrue(second.contains("answer-1"));
        assertTrue(second.contains("second task"));
        assertEquals("first task", original.getTaskPrompt());
        assertEquals(1, original.getMessages().size());
        assertEquals("alpha evidence", original.getMessages().get(0).getTextContent());
        assertOriginalPromptsAndOptions(endpoint, requests.get(1));

        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(B)) {
            client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "other CVE task", "isolated gamma evidence"));
            client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "continue gamma", "gamma"));
        }
        assertFalse(requests.get(2).toString().contains("alpha evidence"));
        assertTrue(requests.get(3).toString().contains("isolated gamma evidence"));
        assertFalse(requests.get(3).toString().contains(A));
        assertFalse(requests.get(3).toString().contains("alpha evidence"));
        assertNull(LlmConversationContext.getCveId());

        service.close();
        service = service();
        client = client(endpoint);
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "resume task", "alpha"));
        }
        assertTrue(requests.get(4).toString().contains("alpha evidence"));
        assertFalse(requests.get(4).toString().contains("isolated gamma evidence"));
        client.chat(LlmRequest.diagnostic("connectivity", A + " mentioned without a pipeline scope"));
        assertFalse(requests.get(5).toString().contains("Archived LLM context"));
        try (OptChatService.Lease lease = service.borrow(A)) {
            assertEquals(3, lease.getMemory().exchangeCount());
            String prompt = extractHistory(endpoint, requests.get(4));
            assertTrue(Utf8Text.bytes(prompt) <= 32768);
            assertTrue(lease.getMemory().exchangeForMessage(1).path("request").path("tools").isArray());
        }
    }

    @ParameterizedTest
    @EnumSource(LlmEndpoint.class)
    void streamsOnAnotherThreadWithTheCapturedCveAndPersistsEachSubscriptionOnce(LlmEndpoint endpoint) throws Exception {
        OpenAiCompatClient client = client(endpoint);
        Flux<String> stream;
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            stream = client.chatStream(LlmRequest.generation(LlmPromptStage.REASONING, "stream task", "stream evidence"));
        }
        assertTrue(requests.isEmpty());
        assertFalse(Files.exists(workspace.getCvePath(A).resolve("optchat")));
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(B)) {
            assertEquals(Arrays.asList("stream", " answer"), stream.subscribeOn(Schedulers.boundedElastic()).collectList().block());
            assertEquals(B, LlmConversationContext.getCveId());
            assertEquals(Arrays.asList("stream", " answer"), stream.subscribeOn(Schedulers.boundedElastic()).collectList().block());
        }
        assertFalse(Files.exists(workspace.getCvePath(B).resolve("optchat")));
        try (OptChatService.Lease lease = service.borrow(A)) {
            assertEquals(2, lease.getMemory().exchangeCount());
            JsonNode raw = lease.getMemory().exchangeForMessage(1);
            assertEquals("stream answer", raw.path("response").path("content").asText());
            assertEquals("complete", raw.path("status").asText());
        }
        assertTrue(requests.get(1).toString().contains("stream answer"));
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "continue", "stream answer"));
        }
        assertTrue(requests.get(2).toString().contains("stream evidence"));
        assertOriginalPromptsAndOptions(endpoint, requests.get(2));
    }

    @ParameterizedTest
    @EnumSource(LlmEndpoint.class)
    void contextInjectionPreservesAgentToolDefinitionsAndCallResultPairing(LlmEndpoint endpoint) throws Exception {
        OpenAiCompatClient client = client(endpoint);
        List<LlmRequest.Message> messages = Arrays.asList(LlmRequest.Message.user("inspect"),
                LlmRequest.Message.assistantWithBlocks(Collections.singletonList(LlmRequest.ContentBlock.toolUse(
                        "call-1", "lookup", mapper.createObjectNode().put("id", 7)))),
                LlmRequest.Message.toolResults(Collections.singletonList(LlmRequest.ContentBlock.toolResult("call-1", "record-7"))),
                LlmRequest.Message.user("continue"));
        LlmRequest request = LlmRequest.agent(LlmPromptStage.ARTIFACT_GENERATION, "agent task", messages,
                Collections.singletonList(new LlmRequest.ToolDef("lookup", "Lookup a record", Collections.singletonMap("type", "object"))));
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "seed", "earlier evidence"));
            client.chat(request);
        }
        JsonNode body = requests.get(1);
        assertTrue(body.toString().contains("earlier evidence"));
        assertEquals(4, request.getMessages().size());
        assertEquals("auto", request.getToolChoice());
        if (endpoint == LlmEndpoint.CHAT_COMPLETIONS) {
            assertEquals("lookup", body.path("tools").path(0).path("function").path("name").asText());
            assertEquals("auto", body.path("tool_choice").asText());
            assertEquals("call-1", body.path("messages").path(5).path("tool_calls").path(0).path("id").asText());
            assertEquals("tool", body.path("messages").path(6).path("role").asText());
            assertEquals("call-1", body.path("messages").path(6).path("tool_call_id").asText());
        } else if (endpoint == LlmEndpoint.MESSAGES) {
            assertEquals("lookup", body.path("tools").path(0).path("name").asText());
            assertEquals("auto", body.path("tool_choice").path("type").asText());
            assertEquals("call-1", body.path("messages").path(1).path("content").path(0).path("id").asText());
            assertEquals("tool_result", body.path("messages").path(2).path("content").path(0).path("type").asText());
            assertEquals("call-1", body.path("messages").path(2).path("content").path(0).path("tool_use_id").asText());
        } else {
            assertEquals("lookup", body.path("tools").path(0).path("name").asText());
            assertEquals("auto", body.path("tool_choice").asText());
            assertEquals("function_call", body.path("input").path(4).path("type").asText());
            assertEquals("call-1", body.path("input").path(4).path("call_id").asText());
            assertEquals("function_call_output", body.path("input").path(5).path("type").asText());
            assertEquals("call-1", body.path("input").path(5).path("call_id").asText());
        }
        try (OptChatService.Lease lease = service.borrow(A)) {
            JsonNode saved = lease.getMemory().exchangeForMessage(lease.getMemory().size() - 1);
            assertEquals("lookup", saved.path("request").path("tools").path(0).path("name").asText());
            assertEquals("record-7", saved.path("request").path("messages").path(2).path("content").path(0).path("content").asText());
        }
    }

    private OptChatService service() {
        return new OptChatService(workspace, mapper, input -> "Historical finding", new OptChatProperties());
    }

    private OpenAiCompatClient client(LlmEndpoint endpoint) {
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        LlmConfigProvider configs = () -> new LlmConfigProvider.ActiveConfig(baseUrl, "test-key", "test-model", endpoint.getPath());
        PromptManager prompts = mock(PromptManager.class);
        when(prompts.resolve(any())).thenAnswer(invocation -> new PromptContext("original global JSON", invocation.getArgument(0) == null ? null : "original stage"));
        OpenAiCompatClient client = new OpenAiCompatClient(configs, new LlmCallerFactory(null, null), mapper, prompts,
                baseUrl, "", "test-model", endpoint.getPath());
        client.setContextHooks(Collections.singletonList(new OptChatHook(service, mapper)));
        return client;
    }

    private void handle(HttpExchange exchange) throws IOException {
        JsonNode body = mapper.readTree(StreamUtils.copyToByteArray(exchange.getRequestBody()));
        requests.add(body);
        String path = exchange.getRequestURI().getPath();
        boolean stream = body.path("stream").asBoolean();
        String response = stream ? streamReply(path) : reply(path, "answer-" + requests.size());
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private String reply(String endpoint, String text) {
        if (endpoint.endsWith("/messages")) return "{\"model\":\"test-model\",\"content\":[{\"type\":\"text\",\"text\":\"" + text
                + "\"}],\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":7,\"output_tokens\":3}}";
        if (endpoint.endsWith("/responses")) return "{\"model\":\"test-model\",\"status\":\"completed\",\"output\":[{\"type\":\"message\","
                + "\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"" + text
                + "\"}]}],\"usage\":{\"input_tokens\":7,\"output_tokens\":3}}";
        return "{\"model\":\"test-model\",\"choices\":[{\"message\":{\"content\":\"" + text
                + "\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}";
    }

    private String streamReply(String endpoint) {
        StringBuilder result = new StringBuilder();
        for (String text : new String[]{"stream", " answer"}) {
            String event;
            if (endpoint.endsWith("/messages")) event = "{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"" + text + "\"}}";
            else if (endpoint.endsWith("/responses")) event = "{\"type\":\"response.output_text.delta\",\"delta\":\"" + text + "\"}";
            else event = "{\"choices\":[{\"delta\":{\"content\":\"" + text + "\"}}]}";
            result.append("data: ").append(event).append("\n\n");
        }
        return result.append("data: [DONE]\n\n").toString();
    }

    private void assertOriginalPromptsAndOptions(LlmEndpoint endpoint, JsonNode body) {
        assertEquals("test-model", body.path("model").asText());
        assertEquals(0.1, body.path("temperature").asDouble());
        assertTrue(body.toString().contains("original global"));
        assertTrue(body.toString().contains("original stage"));
        if (endpoint == LlmEndpoint.CHAT_COMPLETIONS) {
            assertEquals("json_object", body.path("response_format").path("type").asText());
            assertEquals("original global JSON", body.path("messages").path(0).path("content").asText());
        } else if (endpoint == LlmEndpoint.RESPONSES) {
            assertEquals("original global JSON", body.path("instructions").asText());
            assertEquals("json_object", body.path("text").path("format").path("type").asText());
        } else {
            assertEquals("original global JSON", body.path("system").path(0).path("text").asText());
        }
    }

    private String extractHistory(LlmEndpoint endpoint, JsonNode body) {
        if (endpoint == LlmEndpoint.CHAT_COMPLETIONS) return body.path("messages").path(2).path("content").asText();
        if (endpoint == LlmEndpoint.RESPONSES) return body.path("input").path(1).path("content").path(0).path("text").asText();
        return body.path("messages").path(0).path("content").path(0).path("text").asText();
    }
}
