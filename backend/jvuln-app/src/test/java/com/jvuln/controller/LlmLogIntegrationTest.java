package com.jvuln.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmProtocolCaller;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.PromptContext;
import com.jvuln.llm.impl.LlmConfigProvider.ActiveConfig;
import com.jvuln.store.LlmRequestLogRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.StreamUtils;
import reactor.core.publisher.Flux;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:llm-log-test")
@AutoConfigureMockMvc
@Import(LlmLogIntegrationTest.Users.class)
class LlmLogIntegrationTest {

    private static final String PATH = "/api/logs/llm";
    private static final String PROVIDER_PATH = "/v1/chat/completions";
    private static final String JSON_CVE = "CVE-2026-1001";
    private static final String STREAM_CVE = "CVE-2026-1002";
    private static final String ERROR_BODY = "{ \"error\": \"temporarily unavailable\" }";
    private static final String JSON_BODY = "{ \"choices\": [{\"message\": {\"content\": \"PONG\"}}], "
            + "\"usage\": {\"prompt_tokens\": 24, \"completion_tokens\": 3, "
            + "\"prompt_tokens_details\": {\"cached_tokens\": 0}} }\n";
    private static final String SSE_EVENT = ": keep-alive\r\n\r\n"
            + "id: 1\r\ndata: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\r\n\r\n";
    private static final String SSE_BODY = SSE_EVENT + "data: {\"choices\":[],\r\n"
            + "data: \"usage\":{\"prompt_tokens\":32,\"completion_tokens\":4,"
            + "\"prompt_tokens_details\":{\"cached_tokens\":12}}}\r\n\r\n"
            + "data: [DONE]\r\n\r\n";

    @Autowired private MockMvc mvc;
    @Autowired private LlmCallerFactory callers;
    @Autowired private ObjectMapper mapper;
    @Autowired private LlmRequestLogRepository logs;

    @Test
    void recordsRawJsonAndSseForEachAttemptAndRestrictsAccess() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        CountDownLatch closeStream = new CountDownLatch(1);
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext(PROVIDER_PATH, exchange -> {
            requests.add(StreamUtils.copyToString(exchange.getRequestBody(), StandardCharsets.UTF_8));
            int attempt = requests.size();
            String response = attempt == 1 ? ERROR_BODY : attempt == 2 ? JSON_BODY : attempt == 3 ? SSE_BODY : SSE_EVENT;
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", attempt >= 3 ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(attempt == 1 ? 503 : 200, attempt == 4 ? 0 : bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
                if (attempt == 4) {
                    output.flush();
                    closeStream.await(5, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        provider.start();
        try {
            ActiveConfig config = new ActiveConfig("http://127.0.0.1:" + provider.getAddress().getPort(),
                    "provider-test-key", "model-test", PROVIDER_PATH);
            LlmProtocolCaller caller = callers.createCaller(config, mapper);
            LlmCall call = new LlmCall(LlmRequest.diagnostic("connection test", "PONG"),
                    new PromptContext("You are a test assistant.", null));
            try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(JSON_CVE)) {
                assertEquals("PONG", caller.chat(call).getContent());
            }
            Flux<String> stream;
            try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(STREAM_CVE)) {
                stream = caller.chatStream(call);
            }
            assertEquals(Collections.singletonList("你好"), stream.collectList().block(Duration.ofSeconds(5)));
            assertEquals(Collections.singletonList("你好"),
                    caller.chatStream(call).take(1).collectList().block(Duration.ofSeconds(5)));
        } finally {
            closeStream.countDown();
            provider.stop(0);
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (logs.count() < 4 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }

        assertFalse(mapper.readTree(requests.get(1)).has("stream_options"));
        assertTrue(mapper.readTree(requests.get(2)).path("stream_options").path("include_usage").asBoolean());
        assertEntry(1, requests.get(3), SSE_EVENT, 200, "CANCELLED", true, null, null, null, null);
        assertEntry(2, requests.get(2), SSE_BODY, 200, "COMPLETED", true, STREAM_CVE, 32, 4, 12);
        assertEntry(3, requests.get(1), JSON_BODY, 200, "COMPLETED", false, JSON_CVE, 24, 3, 0);
        long failedId = assertEntry(4, requests.get(0), ERROR_BODY, 503, "FAILED", false, JSON_CVE, null, null, null);
        for (String path : new String[] { PATH, PATH + "/" + failedId, "/h2-console/" }) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).headers(credentials("viewer"))).andExpect(status().isForbidden());
        }
        mvc.perform(get(PATH + "/0").headers(credentials("admin"))).andExpect(status().isNotFound());
        mvc.perform(get(PATH).param("size", "101").headers(credentials("admin"))).andExpect(status().isBadRequest());
    }

    private long assertEntry(int page, String request, String response, int statusCode, String outcome,
                             boolean streaming, String cveId, Integer input, Integer output, Integer cached) throws Exception {
        JsonNode list = mapper.readTree(mvc.perform(get(PATH).param("page", String.valueOf(page)).param("size", "1")
                        .headers(credentials("admin"))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsByteArray());
        assertEquals(4, list.path("total").asInt());
        assertEquals(1, list.path("items").size());
        JsonNode summary = list.path("items").get(0);
        assertEquals(statusCode, summary.path("httpStatus").asInt());
        assertEquals(outcome, summary.path("outcome").asText());
        assertEquals(streaming, summary.path("streaming").asBoolean());
        assertEquals(mapper.valueToTree(cveId), summary.path("cveId"));
        assertTrue(summary.path("startedAt").isTextual());
        assertFalse(summary.has("requestBody"));
        assertFalse(summary.has("responseBody"));
        assertEquals(mapper.valueToTree(input), summary.path("requestTokens"));
        assertEquals(mapper.valueToTree(output), summary.path("responseTokens"));
        assertEquals(mapper.valueToTree(cached), summary.path("cachedTokens"));

        long id = summary.path("id").asLong();
        JsonNode detail = mapper.readTree(mvc.perform(get(PATH + "/" + id).headers(credentials("admin")))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn().getResponse().getContentAsByteArray());
        assertEquals(request, detail.path("requestBody").asText());
        assertEquals(response, detail.path("responseBody").asText());
        assertEquals(summary.path("cveId"), detail.path("cveId"));
        assertEquals(summary.path("requestTokens"), detail.path("requestTokens"));
        assertEquals(summary.path("responseTokens"), detail.path("responseTokens"));
        assertEquals(summary.path("cachedTokens"), detail.path("cachedTokens"));
        return id;
    }

    private static HttpHeaders credentials(String user) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBasicAuth(user, "test");
        return headers;
    }

    @TestConfiguration
    static class Users {
        @Bean
        UserDetailsService testUsers() {
            return new InMemoryUserDetailsManager(
                    User.withUsername("admin").password("{noop}test").roles("ADMIN").build(),
                    User.withUsername("viewer").password("{noop}test").roles("USER").build());
        }
    }
}
