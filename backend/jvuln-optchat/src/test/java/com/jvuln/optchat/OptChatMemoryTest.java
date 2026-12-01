package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmJsonCodec;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptContext;
import com.jvuln.util.Utf8Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class OptChatMemoryTest {
    private static final String CVE = "CVE-2026-1001";
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmJsonCodec codec = new LlmJsonCodec(mapper);
    private final OptChatProperties options = new OptChatProperties();
    private final List<OptChatMemory> opened = new ArrayList<>();
    private ScheduledThreadPoolExecutor executor;

    @BeforeEach
    void setUp() {
        options.setViewBytes(4096);
        options.setNodeBytes(256);
        options.setRecallBytes(512);
        options.setRetryMs(30);
        executor = new ScheduledThreadPoolExecutor(2);
        executor.setRemoveOnCancelPolicy(true);
    }

    @AfterEach
    void close() {
        for (OptChatMemory memory : opened) memory.close();
        executor.shutdownNow();
    }

    @Test
    void storesLongExchangesExactlyWhileTheSummaryViewCoversTheEntireHistoryWithinBudget() throws Exception {
        OptChatMemory memory = open(input -> "Historical fragment: " + Utf8Text.head(input.getSource(), 180));
        String padding = String.join("", Collections.nCopies(25000, "漏洞🧪"));
        String original = "BEGIN " + padding + " MIDDLE_EXACT_IDENTIFIER_937 " + padding + " END";
        String answer = original + " confirmed model output";
        append(memory, LlmRequest.reasoning(LlmPromptStage.REASONING, "investigate", original), answer);
        for (int i = 0; i < 80; i++) {
            append(memory, LlmRequest.reasoning(LlmPromptStage.REASONING, "task-" + i, "finding-" + i), "answer-" + i);
        }
        assertEquals(81, memory.exchangeCount());
        assertTrue(memory.awaitSummaries(15000));
        assertEquals(expectedNodes(memory.size()), memory.nodeCount());
        String rendered = memory.render();
        assertTrue(Utf8Text.bytes(rendered) <= options.getViewBytes());
        assertTrue(assertCoverage(rendered, memory.size()), "long context must actually use merged summary ranges");
        assertTrue(rendered.contains("+"));
        JsonNode raw = memory.exchangeForMessage(1);
        assertEquals(original, raw.path("request").path("messages").path(0).path("content").asText());
        assertEquals(answer, raw.path("response").path("content").asText());
        assertEquals(7, raw.path("response").path("promptTokens").asInt());
        assertFalse(raw.path("request").has("contextPrompt"));
        assertEquals(1, memory.search("MIDDLE_EXACT_IDENTIFIER_937", 2, 10).get(0).getId());
        assertTrue(memory.zoom(1, 1, original.indexOf("MIDDLE_EXACT_IDENTIFIER_937"), 80).contains("MIDDLE_EXACT_IDENTIFIER_937"));

        String savedView = memory.render();
        memory.close();
        OptChatMemory reopened = open(input -> { throw new AssertionError("the saved tree must be reused"); });
        assertEquals(savedView, reopened.render());
        assertEquals(81, reopened.exchangeCount());
        assertEquals(original, reopened.exchangeForMessage(1).path("request").path("messages").path(0).path("content").asText());
    }

    @Test
    void growingAgentHistoryLogsOnlyNewMessagesAndResumesItsCursorAfterRestart() throws Exception {
        OptChatMemory memory = open(input -> "Historical tool activity");
        List<LlmRequest.Message> messages = new ArrayList<>();
        messages.add(LlmRequest.Message.user("inspect project"));
        LlmRequest.ToolDef tool = new LlmRequest.ToolDef("read_file", "Read a file", Collections.singletonMap("type", "object"));
        List<LlmRequest.ContentBlock> firstBlocks = Arrays.asList(LlmRequest.ContentBlock.text("Read the source"),
                LlmRequest.ContentBlock.toolUse("call-1", "read_file", mapper.createObjectNode().put("path", "src/Fix.java")));
        LlmResponse first = new LlmResponse("Read the source", 10, 3, "test", "tool_calls", firstBlocks);
        memory.append(snapshot(LlmRequest.agent(LlmPromptStage.ARTIFACT_GENERATION, "agent task", messages,
                Collections.singletonList(tool))), codec.response(first), "complete", null);
        assertEquals(4, memory.size());
        messages.add(LlmRequest.Message.assistantWithBlocks(firstBlocks));
        String toolOutput = String.join("", Collections.nCopies(20000, "source output\n"));
        messages.add(LlmRequest.Message.toolResults(Collections.singletonList(LlmRequest.ContentBlock.toolResult("call-1", toolOutput))));
        messages.add(LlmRequest.Message.user("continue"));
        LlmRequest second = LlmRequest.agent(LlmPromptStage.ARTIFACT_GENERATION, "agent task", messages, Collections.singletonList(tool));
        append(memory, second, "Reviewed file");
        assertEquals(7, memory.size());
        assertTrue(memory.exchangeForMessage(4).path("entries").path(0).path("text").asText().contains(toolOutput));
        assertTrue(memory.awaitSummaries(5000));
        memory.close();

        OptChatMemory reopened = open(input -> "Historical tool activity");
        messages.add(LlmRequest.Message.assistant("Reviewed file"));
        messages.add(LlmRequest.Message.user("finalize"));
        append(reopened, LlmRequest.agent(LlmPromptStage.ARTIFACT_GENERATION, "agent task", messages,
                Collections.singletonList(tool)), "Done");
        assertEquals(9, reopened.size());
        assertEquals(3, reopened.exchangeCount());
        assertEquals("call-1", reopened.exchangeForMessage(8).path("request").path("messages").path(1)
                .path("content").path(1).path("id").asText());
    }

    @Test
    void pendingAndFailedCompactorsKeepPromptsBoundedAndRetryInTheBackground() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        OptChatMemory memory = open(input -> {
            assertEquals(CVE, LlmConversationContext.getCveId());
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            if (calls.incrementAndGet() == 1) throw new IOException("temporary provider outage");
            return "Recovered confirmed finding";
        });
        try {
            append(memory, LlmRequest.reasoning(LlmPromptStage.REASONING, "investigate",
                    String.join("", Collections.nCopies(5000, "context "))), "answer");
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals(1, memory.exchangeCount());
            String prompt = memory.prompt(CVE, snapshot(LlmRequest.reasoning(LlmPromptStage.REASONING, "next", "context")));
            assertTrue(Utf8Text.bytes(prompt) <= options.getViewBytes());
            assertTrue(prompt.contains("summary pending"));
            assertFalse(memory.awaitSummaries(1));
        } finally {
            release.countDown();
        }
        assertTrue(memory.awaitSummaries(5000));
        assertTrue(calls.get() >= 2);
        assertNull(memory.getLastError());
        assertTrue(memory.render().contains("Recovered confirmed finding"));
    }

    @Test
    void refusedSummariesKeepAnExplicitFallbackAndExactArchive() throws Exception {
        OptChatMemory memory = open(input -> { throw new OptChatCompressor.Refused("no summary"); });
        String text = String.join("", Collections.nCopies(1000, "unresolved evidence "));
        append(memory, LlmRequest.reasoning(LlmPromptStage.REASONING, "inspect", text), "inconclusive");
        assertTrue(memory.awaitSummaries(5000));
        assertTrue(memory.render().contains("summary unavailable"));
        assertEquals(text, memory.exchangeForMessage(1).path("request").path("messages").path(0).path("content").asText());
    }

    @Test
    void imageBytesRemainInTheArchiveAndReachTheLeafCompressor() throws Exception {
        AtomicInteger images = new AtomicInteger();
        OptChatMemory memory = open(input -> {
            if (!input.getImages().isEmpty()) {
                assertEquals("image/png", input.getImages().get(0).getMediaType());
                assertEquals("aW1hZ2UtYnl0ZXM=", input.getImages().get(0).getBase64Data());
                assertTrue(input.getSource().contains("[image "));
                images.incrementAndGet();
            }
            return "Historical image observation";
        });
        LlmRequest request = LlmRequest.generation(LlmPromptStage.INTELLIGENCE, "inspect reference", Collections.singletonList(
                new LlmRequest.Message("user", Collections.singletonList(LlmRequest.ContentBlock.image("image/png", "aW1hZ2UtYnl0ZXM=")))));
        append(memory, request, "observed image");
        assertTrue(memory.awaitSummaries(5000));
        assertEquals(1, images.get());
        assertEquals("aW1hZ2UtYnl0ZXM=", memory.exchangeForMessage(1).path("request").path("messages").path(0)
                .path("content").path(0).path("base64Data").asText());
    }

    @Test
    void invalidViewAndTornTailRecoverFromTheAuthoritativeLog() throws Exception {
        OptChatMemory memory = open(input -> "Historical finding");
        for (int i = 0; i < 30; i++) append(memory,
                LlmRequest.reasoning(LlmPromptStage.REASONING, "task-" + i, "fact-" + i), "reply-" + i);
        assertTrue(memory.awaitSummaries(5000));
        int count = memory.size();
        memory.close();
        Files.write(directory.resolve("view.json"), "invalid view".getBytes(StandardCharsets.UTF_8));
        Files.write(directory.resolve("log.jsonl"), "{\"unfinished\":".getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.APPEND);
        OptChatMemory reopened = open(input -> {
            if (input.getPart().end() <= count) throw new AssertionError("reuse the existing tree");
            return "Historical new finding";
        });
        assertEquals(count, reopened.size());
        assertEquals(30, reopened.exchangeCount());
        assertCoverage(reopened.render(), count);
        assertEquals("fact-0", reopened.exchangeForMessage(1).path("request").path("messages").path(0).path("content").asText());
        append(reopened, LlmRequest.reasoning(LlmPromptStage.REASONING, "new", "new fact"), "new answer");
        assertEquals(31, reopened.exchangeCount());
    }

    private OptChatMemory open(OptChatCompressor compressor) throws IOException {
        OptChatMemory memory = new OptChatMemory(directory, CVE, mapper, compressor, options, executor);
        opened.add(memory);
        return memory;
    }

    private JsonNode snapshot(LlmRequest request) { return codec.request(new LlmCall(request, new PromptContext("global", "stage"))); }

    private void append(OptChatMemory memory, LlmRequest request, String text) throws IOException {
        memory.append(snapshot(request), codec.response(new LlmResponse(text, 7, 3, "test", "stop")), "complete", null);
    }

    private int expectedNodes(int messages) {
        int total = 0;
        for (int n = messages; n > 0; n /= 2) total += n;
        return total;
    }

    private boolean assertCoverage(String view, int messages) {
        Matcher lines = Pattern.compile("^(\\d+)\\+(\\d+)\\|", Pattern.MULTILINE).matcher(view);
        long covered = 0;
        boolean merged = false;
        while (lines.find()) {
            long start = Long.parseLong(lines.group(1));
            long count = Long.parseLong(lines.group(2));
            assertEquals(covered, start, "summary ranges must tile all messages without gaps or duplicates");
            assertEquals(0, start % count);
            assertEquals(1, Long.bitCount(count));
            covered += count;
            merged |= count > 1;
        }
        assertEquals(messages, covered);
        return merged;
    }
}
