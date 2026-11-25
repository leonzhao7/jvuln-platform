package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmProtocolCaller;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptContext;
import com.jvuln.llm.PromptManager;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.impl.OpenAiCompatClient;
import com.jvuln.store.WorkspaceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OptChatLifecycleTest {
    private static final String A = "CVE-2026-1001";
    private static final String B = "CVE-2026-1002";
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OptChatProperties options = new OptChatProperties();
    private final LlmProtocolCaller transport = mock(LlmProtocolCaller.class);
    private final LlmResponse answer = new LlmResponse("answer", 7, 3, "test", "stop");
    private OptChatService service;
    private OpenAiCompatClient client;

    @BeforeEach
    void setUp() {
        service = new OptChatService(new WorkspaceManager(directory.toString(), mapper), mapper,
                input -> "Historical finding", options);
        LlmCallerFactory factory = mock(LlmCallerFactory.class);
        when(factory.createCaller(any(), any())).thenReturn(transport);
        when(transport.chat(any())).thenReturn(answer);
        PromptManager prompts = mock(PromptManager.class);
        when(prompts.resolve(any())).thenReturn(new PromptContext("global JSON", "stage"));
        LlmConfigProvider configs = () -> new LlmConfigProvider.ActiveConfig("http://unused", "", "test", "/v1/chat/completions");
        client = new OpenAiCompatClient(configs, factory, mapper, prompts, "http://unused", "", "test", "/v1/chat/completions");
        client.setContextHooks(Collections.singletonList(new OptChatHook(service, mapper)));
    }

    @AfterEach
    void close() { service.close(); LlmConversationContext.clear(); }

    @Test
    void concurrentlyRunningCvesNeverShareHistoryOrRawExchangeRecords() throws Exception {
        when(transport.chat(any())).thenAnswer(invocation -> {
            String cve = LlmConversationContext.getCveId();
            String other = A.equals(cve) ? B : A;
            LlmCall call = invocation.getArgument(0);
            if (call.getContextPrompt() != null) {
                assertTrue(call.getContextPrompt().contains(cve));
                assertFalse(call.getContextPrompt().contains(other));
            }
            return new LlmResponse("result for " + cve, 7, 3, "test", "stop");
        });
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        try {
            Future<?> first = workers.submit(() -> runCve(A, ready));
            Future<?> second = workers.submit(() -> runCve(B, ready));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }
        for (String cve : new String[]{A, B}) {
            try (OptChatService.Lease lease = service.borrow(cve)) {
                OptChatMemory memory = lease.getMemory();
                assertEquals(10, memory.exchangeCount());
                JsonNode first = memory.exchangeForMessage(1);
                assertEquals(cve, first.path("cveId").asText());
                assertEquals("result for " + cve, first.path("response").path("content").asText());
                assertFalse(memory.render().contains(A.equals(cve) ? B : A));
            }
        }
    }

    private void runCve(String cve, CountDownLatch ready) {
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(cve)) {
            ready.countDown();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 10; i++) {
                client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "task " + i, "evidence for " + cve));
            }
        } catch (InterruptedException error) {
            throw new IllegalStateException(error);
        }
    }

    @Test
    void storageFailurePreservesTheProviderResultAndExistingBytes() throws Exception {
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            assertSame(answer, client.chat(request()));
            Path log = directory.resolve(A).resolve("optchat/log.jsonl");
            Files.write(log, "corrupt\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
            byte[] bytes = Files.readAllBytes(log);
            assertSame(answer, client.chat(request()));
            assertArrayEquals(bytes, Files.readAllBytes(log));
        }
    }

    @Test
    void streamFailureAndCancellationArchivePartialTextWithoutClaimingCompletion() throws Exception {
        RuntimeException failure = new IllegalArgumentException("provider disconnected");
        when(transport.chatStream(any())).thenReturn(Flux.concat(Flux.just("partial"), Flux.error(failure)));
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            assertSame(failure, assertThrows(RuntimeException.class, () -> client.chatStream(request()).blockLast()));
            when(transport.chatStream(any())).thenReturn(Flux.concat(Flux.just("cancelled partial"), Flux.never()));
            assertEquals(Collections.singletonList("cancelled partial"), client.chatStream(request()).take(1).collectList().block());
        }
        try (OptChatService.Lease lease = service.borrow(A)) {
            OptChatMemory memory = lease.getMemory();
            assertEquals(2, memory.exchangeCount());
            JsonNode first = memory.exchangeForMessage(1);
            assertEquals("failed", first.path("status").asText());
            assertEquals("partial", first.path("response").path("content").asText());
            JsonNode second = memory.exchangeForMessage(memory.size() - 1);
            assertEquals("cancelled", second.path("status").asText());
            assertEquals("cancelled partial", second.path("response").path("content").asText());
            assertTrue(second.path("entries").toString().contains("cancelled"));
        }
    }

    @Test
    void unboundRequestsDiagnosticsAndInvalidCvesCannotCreateOrMixMemories() {
        assertSame(answer, client.chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "task", A + " in payload only")));
        assertFalse(Files.exists(directory.resolve(A)));
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) {
            assertSame(answer, client.chat(LlmRequest.diagnostic("diagnostic", "PONG")));
        }
        assertFalse(Files.exists(directory.resolve(A)));
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve("../outside")) {
            assertSame(answer, client.chat(request()));
        }
        assertFalse(Files.exists(directory.resolve("outside")));
    }

    @Test
    void cacheEvictionNeverClosesAnActiveExchangeAndCanReloadItsArchive() throws Exception {
        options.setMaxLoadedCves(1);
        OptChatMemory active;
        try (OptChatService.Lease first = service.borrow(A)) {
            active = first.getMemory();
            try (OptChatService.Lease other = service.borrow(B);
                 OptChatService.Lease again = service.borrow(A)) {
                assertSame(active, again.getMemory());
            }
            try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(A)) { client.chat(request()); }
        }
        try (OptChatService.Lease other = service.borrow(B)) { assertNotNull(other.getMemory()); }
        try (OptChatService.Lease reopened = service.borrow(A)) {
            assertNotSame(active, reopened.getMemory());
            assertEquals(1, reopened.getMemory().exchangeCount());
            assertEquals("payload", reopened.getMemory().exchangeForMessage(1).path("request").path("messages").path(0).path("content").asText());
        }
    }

    private LlmRequest request() { return LlmRequest.reasoning(LlmPromptStage.REASONING, "task", "payload"); }
}
