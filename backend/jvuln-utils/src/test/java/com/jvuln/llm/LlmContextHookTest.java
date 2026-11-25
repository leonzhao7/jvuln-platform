package com.jvuln.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.impl.OpenAiCompatClient;
import com.jvuln.llm.util.LlmUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LlmContextHookTest {
    private final Transport transport = new Transport();
    private final OpenAiCompatClient client = client();

    @AfterEach
    void clearContext() { LlmConversationContext.clear(); }

    @Test
    void optionalHooksPreserveOriginalRequestResponseAndProviderErrors() {
        RecordingHook hook = new RecordingHook();
        client.setContextHooks(Arrays.asList((call, model) -> { throw new IllegalStateException("extension unavailable"); }, hook));
        LlmRequest request = request();
        LlmResponse response = client.chat(request);
        assertSame(transport.response, response);
        assertSame(request, transport.call.getRequest());
        assertEquals("task", request.getTaskPrompt());
        assertEquals("payload", request.getMessages().get(0).getTextContent());
        assertEquals("history", transport.call.getContextPrompt());
        assertSame(response, hook.records.get(0).response);

        RuntimeException error = new IllegalArgumentException("provider error");
        transport.error = error;
        assertSame(error, assertThrows(RuntimeException.class, () -> client.chat(request)));
        assertSame(error, hook.records.get(1).error);
    }

    @Test
    void afterHookFailuresCannotMaskAResponseOrError() {
        client.setContextHooks(Collections.singletonList((call, model) -> new LlmContextHook.Exchange() {
            public LlmCall getCall() { return call; }
            public void complete(LlmResponse response) { throw new IllegalStateException("disk full"); }
            public void failed(Throwable error, String partial) { throw new IllegalStateException("disk full"); }
        }));
        assertSame(transport.response, client.chat(request()));
        RuntimeException error = new IllegalArgumentException("provider error");
        transport.error = error;
        assertSame(error, assertThrows(RuntimeException.class, () -> client.chat(request())));
    }

    @Test
    void noHooksKeepTheOriginalStreamConstructionPath() {
        Flux<String> stream = client.chatStream(request());
        assertEquals(1, transport.streamCalls);
        assertSame(transport.stream, stream);
        assertNull(transport.call.getContextPrompt());
    }

    @Test
    void lazyStreamCapturesCveAndCreatesAnIndependentExchangePerSubscription() {
        RecordingHook hook = new RecordingHook();
        client.setContextHooks(Collections.singletonList(hook));
        Flux<String> stream;
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve("CVE-2026-1001")) {
            LlmConversationContext.setRelevantDiff("diff-A");
            stream = client.chatStream(request());
        }
        assertEquals(0, hook.records.size());
        assertEquals(0, transport.streamCalls);
        assertNull(LlmConversationContext.getCveId());
        assertEquals(Arrays.asList("hel", "lo"), stream.subscribeOn(Schedulers.boundedElastic()).collectList().block());
        assertEquals(Arrays.asList("hel", "lo"), stream.subscribeOn(Schedulers.boundedElastic()).collectList().block());
        assertEquals(2, hook.records.size());
        for (Record record : hook.records) {
            assertEquals("CVE-2026-1001", record.cveId);
            assertEquals("diff-A", record.diff);
            assertEquals("hello", record.response.getContent());
        }
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
    }

    @Test
    void streamErrorAndCancellationKeepPartialTextAndTerminalStatus() {
        RecordingHook hook = new RecordingHook();
        client.setContextHooks(Collections.singletonList(hook));
        RuntimeException error = new IllegalArgumentException("stream failed");
        transport.stream = Flux.concat(Flux.just("partial"), Flux.error(error));
        assertSame(error, assertThrows(RuntimeException.class, () -> client.chatStream(request()).blockLast()));
        assertEquals("partial", hook.records.get(0).partial);
        assertSame(error, hook.records.get(0).error);
        assertNull(hook.records.get(0).response);

        transport.stream = Flux.concat(Flux.just("first"), Flux.never());
        assertEquals(Collections.singletonList("first"), client.chatStream(request()).take(1).collectList().block());
        assertEquals("first", hook.records.get(1).partial);
        assertTrue(hook.records.get(1).error instanceof CancellationException);
        assertNull(hook.records.get(1).response);
    }

    @Test
    void nestedCvesIsolateDiffsAndRestoreTheCallingScope() {
        try (LlmConversationContext.Scope outer = LlmConversationContext.bindCve("CVE-2026-1001")) {
            LlmConversationContext.setRelevantDiff("diff-A");
            try (LlmConversationContext.Scope inner = LlmConversationContext.bindCve("CVE-2026-1002")) {
                assertNull(LlmConversationContext.getRelevantDiff());
                assertEquals("CVE-2026-1002", LlmConversationContext.getCveId());
                LlmConversationContext.setRelevantDiff("diff-B");
            }
            assertEquals("CVE-2026-1001", LlmConversationContext.getCveId());
            assertEquals("diff-A", LlmConversationContext.getRelevantDiff());
        }
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
    }

    @Test
    void streamingRetryUtilityRebindsTheCveForEachDeferredAttempt() {
        RecordingHook hook = new RecordingHook();
        client.setContextHooks(Collections.singletonList(hook));
        AtomicInteger attempts = new AtomicInteger();
        transport.stream = Flux.defer(() -> attempts.incrementAndGet() == 1
                ? Flux.error(new IllegalStateException("temporary stream failure")) : Flux.just("recovered"));
        Flux<String> stream;
        try (LlmConversationContext.Scope ignored = LlmConversationContext.bindCve("CVE-2026-1001")) {
            stream = LlmUtil.executeStreamWithRetry(() -> client.chatStream(request()), "test");
        }
        assertEquals("recovered", stream.subscribeOn(Schedulers.boundedElastic()).blockLast());
        assertEquals(2, hook.records.size());
        assertEquals("CVE-2026-1001", hook.records.get(0).cveId);
        assertEquals("CVE-2026-1001", hook.records.get(1).cveId);
        assertNotNull(hook.records.get(0).error);
        assertEquals("recovered", hook.records.get(1).response.getContent());
        assertNull(LlmConversationContext.getCveId());
    }

    private LlmRequest request() { return LlmRequest.reasoning(LlmPromptStage.REASONING, "task", "payload"); }

    private OpenAiCompatClient client() {
        LlmConfigProvider configs = () -> new LlmConfigProvider.ActiveConfig("http://unused", "", "test", "/v1/chat/completions");
        LlmCallerFactory factory = new LlmCallerFactory(null, null) {
            public LlmProtocolCaller createCaller(LlmConfigProvider.ActiveConfig config, ObjectMapper mapper) { return transport; }
        };
        return new OpenAiCompatClient(configs, factory, new ObjectMapper(), new PromptManager(new DefaultResourceLoader()),
                "http://unused", "", "test", "/v1/chat/completions");
    }

    private static final class RecordingHook implements LlmContextHook {
        final List<Record> records = new CopyOnWriteArrayList<>();

        public Exchange begin(LlmCall call, String model) {
            Record record = new Record();
            record.cveId = LlmConversationContext.getCveId();
            record.diff = LlmConversationContext.getRelevantDiff();
            records.add(record);
            return new Exchange() {
                public LlmCall getCall() { return new LlmCall(call.getRequest(), call.getPromptContext(), "history"); }
                public void complete(LlmResponse response) { record.response = response; }
                public void failed(Throwable error, String partial) { record.error = error; record.partial = partial; }
            };
        }
    }

    private static final class Record {
        String cveId;
        String diff;
        volatile LlmResponse response;
        volatile Throwable error;
        volatile String partial;
    }

    private static final class Transport implements LlmProtocolCaller {
        LlmCall call;
        RuntimeException error;
        int streamCalls;
        Flux<String> stream = Flux.just("hel", "lo");
        final LlmResponse response = new LlmResponse("answer", 7, 3, "result", "stop");

        public LlmResponse chat(LlmCall call) {
            this.call = call;
            if (error != null) throw error;
            return response;
        }
        public Flux<String> chatStream(LlmCall call) { this.call = call; streamCalls++; return stream; }
        public String getName() { return "test"; }
    }
}
