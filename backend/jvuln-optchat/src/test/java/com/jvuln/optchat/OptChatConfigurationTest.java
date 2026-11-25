package com.jvuln.optchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmContextHook;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OptChatConfigurationTest {
    private static final String CVE = "CVE-2026-1001";
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmProtocolCaller transport = mock(LlmProtocolCaller.class);
    private final LlmResponse answer = new LlmResponse("answer", 3, 1, "main", "stop");
    private final List<LlmConfigProvider.ActiveConfig> calls = new CopyOnWriteArrayList<>();

    @Test
    void disablingTheIndependentModuleLeavesClientCallsUnchangedAndCreatesNoStorage() {
        runner().withPropertyValues("jvuln.optchat.enabled=false").run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(OptChatService.class).doesNotHaveBean(LlmContextHook.class);
            try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(CVE)) {
                assertSame(answer, context.getBean(OpenAiCompatClient.class).chat(request("payload")));
            }
            assertFalse(Files.exists(directory.resolve(CVE)));
            org.mockito.ArgumentCaptor<LlmCall> sent = org.mockito.ArgumentCaptor.forClass(LlmCall.class);
            org.mockito.Mockito.verify(transport).chat(sent.capture());
            assertNull(sent.getValue().getContextPrompt());
        });
    }

    @Test
    void defaultConfigurationWiresOptionalHooksWithoutCyclesAndCompactsWithoutRecursiveLogging() {
        runner().withPropertyValues("jvuln.optchat.compactor-model=summary-model").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(OptChatService.class).hasSingleBean(LlmContextHook.class);
            OpenAiCompatClient client = context.getBean(OpenAiCompatClient.class);
            try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(CVE)) {
                assertSame(answer, client.chat(request(String.join("", Collections.nCopies(2000, "evidence ")))));
            }
            try (OptChatService.Lease lease = context.getBean(OptChatService.class).borrow(CVE)) {
                assertTrue(lease.getMemory().awaitSummaries(5000));
                assertEquals(1, lease.getMemory().exchangeCount(), "summary model calls must bypass the business hook");
            }
            assertTrue(calls.stream().anyMatch(config -> "main-model".equals(config.getModel())));
            assertTrue(calls.stream().anyMatch(config -> "summary-model".equals(config.getModel())));
            for (LlmConfigProvider.ActiveConfig config : calls) {
                assertEquals("/v1/messages", config.getEndpoint());
                assertEquals("test-agent", config.getUserAgent());
            }
        });
    }

    @Test
    void deletingACveStopsItsPendingCompactorBeforeRemovingTheWorkspace() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OptChatCompressor compressor = input -> {
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // Simulate a late provider reply after cancellation.
            } finally {
                finished.countDown();
            }
            return "late summary";
        };
        runner().withBean(OptChatCompressor.class, () -> compressor).run(context -> {
            assertThat(context).hasNotFailed();
            try {
                try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve(CVE)) {
                    context.getBean(OpenAiCompatClient.class).chat(request(String.join("", Collections.nCopies(2000, "evidence "))));
                }
                assertTrue(started.await(2, TimeUnit.SECONDS));
                context.getBean(WorkspaceManager.class).deleteCveWorkspace(CVE);
                assertTrue(finished.await(2, TimeUnit.SECONDS));
                assertFalse(Files.exists(directory.resolve(CVE)));
                try (OptChatService.Lease lease = context.getBean(OptChatService.class).borrow(CVE)) {
                    assertEquals(0, lease.getMemory().exchangeCount());
                }
            } finally {
                release.countDown();
            }
        });
    }

    private ApplicationContextRunner runner() {
        LlmConfigProvider configs = () -> new LlmConfigProvider.ActiveConfig("http://unused", "key", "main-model", "/v1/messages", "test-agent");
        LlmCallerFactory factory = mock(LlmCallerFactory.class);
        when(factory.createCaller(any(), any())).thenAnswer(invocation -> { calls.add(invocation.getArgument(0)); return transport; });
        when(transport.chat(any())).thenAnswer(invocation -> {
            LlmCall call = invocation.getArgument(0);
            return call.getPromptContext().getGlobalPrompt().contains("You maintain a factual historical archive")
                    ? new LlmResponse("Historical evidence summarized", 1, 1, "summary-model", "stop") : answer;
        });
        PromptManager prompts = mock(PromptManager.class);
        when(prompts.resolve(any())).thenReturn(new PromptContext("global JSON", "stage"));
        return new ApplicationContextRunner().withUserConfiguration(OptChatConfiguration.class)
                .withBean(ObjectMapper.class, () -> mapper)
                .withBean(WorkspaceManager.class, () -> new WorkspaceManager(directory.toString(), mapper))
                .withBean(LlmConfigProvider.class, () -> configs)
                .withBean(LlmCallerFactory.class, () -> factory)
                .withBean(OpenAiCompatClient.class, () -> new OpenAiCompatClient(configs, factory, mapper, prompts,
                        "http://unused", "", "main-model", "/v1/messages"));
    }

    private LlmRequest request(String content) { return LlmRequest.reasoning(LlmPromptStage.REASONING, "task", content); }
}
