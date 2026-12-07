package com.jvuln.patcher.analyzer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.*;
import com.jvuln.store.model.CodeAnalysisResult;
import com.jvuln.util.Utf8Text;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AnalysisRelevanceFilterPromptTest {
    private static final int MAX_DIFF_BYTES = 512 * 1024;
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient client = mock(LlmClient.class);
    private final List<JsonNode> prompts = new ArrayList<>();

    @Test void boundsEachBatchAndKeepsEachFileAndItsMethodsTogether() throws Exception {
        List<CodeAnalysisResult> results = new ArrayList<>();
        List<JavaFileChange> changes = new ArrayList<>();
        String diff = String.join("", Collections.nCopies(2000, "+漏洞🧪 \"escaped\" \\path\n"));
        for (int i = 0; i < 40; i++) {
            String path = "p/File" + i + ".java";
            List<CodeAnalysisResult.MethodAnalysis> methods = new ArrayList<>();
            for (int j = 0; j < 32; j++) methods.add(method("method" + j, path + "#method" + j));
            results.add(result(path, methods, Collections.nCopies(1000, "caller -> callee")));
            changes.add(change(path, diff));
        }
        respond(false);
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization",
                "groovy-all", Collections.emptyMap(), results, changes);
        assertEquals(40, filtered.filtered.size());
        assertTrue(prompts.size() > 1);
        for (CodeAnalysisResult result : results) {
            StringBuilder reconstructed = new StringBuilder();
            Set<String> ids = new LinkedHashSet<>();
            int appearances = 0;
            for (JsonNode prompt : prompts) for (JsonNode file : prompt.path("files")) {
                if (!result.getFileName().equals(file.path("fileName").asText())) continue;
                appearances++;
                reconstructed.append(file.path("diff").asText());
                for (JsonNode method : file.path("methods")) ids.add(method.path("methodId").asText());
                assertFalse(file.has("callChain"));
                assertFalse(file.has("fragmentIndex"));
                assertFalse(file.has("fragmentCount"));
                assertEquals(32, file.path("methods").size());
                assertEquals(1000, file.path("callCount").asInt());
            }
            assertEquals(1, appearances);
            assertEquals(diff, reconstructed.toString());
            assertEquals(32, ids.size());
        }
    }

    @Test void keepsTheSecurityFixAtTheTailOfACompleteFileDiff() throws Exception {
        String diff = String.join("", Collections.nCopies(12000, " context line with escaped \\\"text\\\"\n")) + "+allowlisted guardAtTail();\n";
        List<CodeAnalysisResult> results = Arrays.asList(result("p/Guard.java", Collections.singletonList(method("guardAtTail", "p.Guard.guardAtTail()")),
                Collections.emptyList()), result("p/Noise.java", Collections.emptyList(), Collections.emptyList()));
        respond(true);
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all",
                Collections.emptyMap(), results, Arrays.asList(change("p/Guard.java", diff), change("p/Noise.java", "+noise\n")));
        assertEquals(1, prompts.size());
        assertEquals(diff, prompts.get(0).path("files").path(0).path("diff").asText());
        assertEquals(1, filtered.filtered.size());
        assertEquals("p/Guard.java", filtered.filtered.get(0).getFileName());
        assertEquals("guardAtTail", filtered.filtered.get(0).getMethods().get(0).getMethodName());
    }

    @Test void keepsFilesFromAFailedBatchWithoutDiscardingSuccessfulDecisions() throws Exception {
        List<CodeAnalysisResult> results = new ArrayList<>();
        List<JavaFileChange> changes = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String path = "p/File" + i + ".java";
            results.add(result(path, Collections.emptyList(), Collections.emptyList()));
            changes.add(change(path, repeated("x", 20 * 1024)));
        }
        when(client.chat(any())).thenAnswer(invocation -> {
                    LlmRequest request = invocation.getArgument(0);
                    prompts.add(mapper.readTree(request.getMessages().get(0).getTextContent()));
                    throw new IllegalStateException("batch failed");
                })
                .thenAnswer(invocation -> reply(invocation.getArgument(0), true));
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "description", null,
                Collections.emptyMap(), results, changes);
        assertEquals(2, prompts.size());
        Set<String> failedFiles = new LinkedHashSet<>();
        for (JsonNode file : prompts.get(0).path("files")) failedFiles.add(file.path("fileName").asText());
        Set<String> retained = new LinkedHashSet<>();
        for (CodeAnalysisResult file : filtered.filtered) retained.add(file.getFileName());
        assertEquals(failedFiles, retained);
        assertEquals(results.size() - failedFiles.size(), filtered.decisions.stream().filter(d -> !d.isRelevant()).count());
    }

    @Test void sendsManySmallFilesInOneRequestBelowTheDiffBudget() throws Exception {
        List<CodeAnalysisResult> results = new ArrayList<>();
        List<JavaFileChange> changes = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String path = "p/File" + i + ".java";
            List<CodeAnalysisResult.MethodAnalysis> methods = new ArrayList<>();
            for (int j = 0; j < 32; j++) methods.add(method("method" + j, path + "#method" + j));
            results.add(result(path, methods, Collections.emptyList()));
            changes.add(change(path, "+guard();\n"));
        }
        respond(false);
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all",
                Collections.emptyMap(), results, changes);
        assertEquals(1, prompts.size());
        assertEquals(40, prompts.get(0).path("files").size());
        assertEquals(40, filtered.filtered.size());
        for (JsonNode file : prompts.get(0).path("files")) assertEquals(32, file.path("methods").size());
    }

    @Test void anExactly512KiBDiffIsNotSplitByJsonEscapingOrMetadata() throws Exception {
        String diff = repeated("+\"\\\n", MAX_DIFF_BYTES / 4);
        assertEquals(MAX_DIFF_BYTES, Utf8Text.bytes(diff));
        List<CodeAnalysisResult> results = Arrays.asList(result("p/A.java", Collections.emptyList(), Collections.emptyList()),
                result("p/B.java", Collections.emptyList(), Collections.emptyList()));
        respond(false);
        filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all", Collections.emptyMap(), results,
                Arrays.asList(change("p/A.java", diff), change("p/B.java", "")));
        assertEquals(1, prompts.size());
        assertEquals(diff, prompts.get(0).path("files").path(0).path("diff").asText());
        assertTrue(mapper.writeValueAsBytes(prompts.get(0).toString()).length > MAX_DIFF_BYTES);
    }

    @Test void exceedingTheBudgetByOneByteStartsAWholeFileInTheNextBatch() throws Exception {
        String diff = repeated("x", MAX_DIFF_BYTES);
        List<CodeAnalysisResult> results = Arrays.asList(result("p/A.java", Collections.emptyList(), Collections.emptyList()),
                result("p/B.java", Collections.emptyList(), Collections.emptyList()));
        respond(false);
        filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all", Collections.emptyMap(), results,
                Arrays.asList(change("p/A.java", diff), change("p/B.java", "+")));
        assertEquals(2, prompts.size());
        assertEquals(1, prompts.get(0).path("files").size());
        assertEquals(1, prompts.get(1).path("files").size());
        assertEquals(diff, prompts.get(0).path("files").path(0).path("diff").asText());
        assertEquals("p/B.java", prompts.get(1).path("files").path(0).path("fileName").asText());
    }

    @Test void sendsAnOversizedFileAloneWithItsCompleteDiffAndMethods() throws Exception {
        String huge = repeated("x", MAX_DIFF_BYTES + 1) + "\n+allowlisted guardAtTail();\n";
        List<CodeAnalysisResult.MethodAnalysis> methods = Arrays.asList(method("guardAtTail", "p.Huge.guardAtTail()"),
                method("other", "p.Huge.other()"));
        List<CodeAnalysisResult> results = Arrays.asList(result("p/A.java", Collections.emptyList(), Collections.emptyList()),
                result("p/Huge.java", methods, Collections.emptyList()), result("p/B.java", Collections.emptyList(), Collections.emptyList()));
        List<JavaFileChange> changes = Arrays.asList(change("p/A.java", "+noise\n"), change("p/Huge.java", huge), change("p/B.java", "+noise\n"));
        respond(true);
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all",
                Collections.emptyMap(), results, changes);
        assertEquals(3, prompts.size());
        JsonNode files = prompts.get(1).path("files");
        assertEquals(1, files.size());
        assertEquals("p/Huge.java", files.path(0).path("fileName").asText());
        assertEquals(huge, files.path(0).path("diff").asText());
        assertEquals(2, files.path(0).path("methods").size());
        assertEquals(1, filtered.filtered.size());
        assertEquals("p/Huge.java", filtered.filtered.get(0).getFileName());
        assertEquals(1, filtered.filtered.get(0).getMethods().size());
        assertEquals("guardAtTail", filtered.filtered.get(0).getMethods().get(0).getMethodName());
        assertTrue(filtered.decisions.get(1).isCausal());
    }

    @Test void reviewsConsecutiveOversizedFilesInSeparateRequests() throws Exception {
        String huge = repeated("x", MAX_DIFF_BYTES + 1);
        List<CodeAnalysisResult> results = Arrays.asList(result("p/A.java", Collections.emptyList(), Collections.emptyList()),
                result("p/B.java", Collections.emptyList(), Collections.emptyList()));
        respond(false);
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all",
                Collections.emptyMap(), results, Arrays.asList(change("p/A.java", huge), change("p/B.java", huge)));
        assertEquals(2, filtered.filtered.size());
        assertEquals(2, filtered.decisions.size());
        assertEquals(2, prompts.size());
        for (int i = 0; i < prompts.size(); i++) {
            JsonNode files = prompts.get(i).path("files");
            assertEquals(1, files.size());
            assertEquals(results.get(i).getFileName(), files.path(0).path("fileName").asText());
            assertEquals(huge, files.path(0).path("diff").asText());
        }
    }

    @Test void reviewsAnOversizedFileEvenWhenItIsTheOnlyCandidate() throws Exception {
        String huge = repeated("x", MAX_DIFF_BYTES + 1);
        respond(true);
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all",
                Collections.emptyMap(), Collections.singletonList(result("p/Huge.java", Collections.emptyList(), Collections.emptyList())),
                Collections.singletonList(change("p/Huge.java", huge)));
        assertEquals(1, prompts.size());
        assertEquals(1, prompts.get(0).path("files").size());
        assertEquals(huge, prompts.get(0).path("files").path(0).path("diff").asText());
        assertTrue(filtered.filtered.isEmpty());
        assertFalse(filtered.decisions.get(0).isRelevant());
        verify(client, times(1)).chat(any());
    }

    @Test void retainsAFailedOversizedReviewAndContinuesOtherBatches() throws Exception {
        String huge = repeated("x", MAX_DIFF_BYTES + 1);
        List<CodeAnalysisResult> results = Arrays.asList(result("p/Huge.java", Collections.emptyList(), Collections.emptyList()),
                result("p/Noise.java", Collections.emptyList(), Collections.emptyList()));
        when(client.chat(any())).thenAnswer(invocation -> {
            LlmRequest request = invocation.getArgument(0);
            prompts.add(mapper.readTree(request.getMessages().get(0).getTextContent()));
            throw new IllegalStateException("oversized review failed");
        }).thenAnswer(invocation -> reply(invocation.getArgument(0), true));
        AnalysisRelevanceFilter.FilterResult filtered = filter().filterWithDecisions("CVE-2016-6814", "deserialization", "groovy-all",
                Collections.emptyMap(), results, Arrays.asList(change("p/Huge.java", huge), change("p/Noise.java", "+noise\n")));
        assertEquals(2, prompts.size());
        assertEquals(1, prompts.get(0).path("files").size());
        assertEquals(huge, prompts.get(0).path("files").path(0).path("diff").asText());
        assertEquals(1, filtered.filtered.size());
        assertEquals("p/Huge.java", filtered.filtered.get(0).getFileName());
        assertFalse(filtered.decisions.get(1).isRelevant());
    }

    private void respond(boolean onlySecurity) throws Exception {
        when(client.chat(any())).thenAnswer(invocation -> reply(invocation.getArgument(0), onlySecurity));
    }

    @Test void aWrappedInterruptStopsReviewWithoutStartingMoreBatches() throws Exception {
        when(client.chat(any())).thenThrow(new IllegalStateException(new InterruptedException("cancelled")));
        List<CodeAnalysisResult> results = Arrays.asList(result("p/A.java", Collections.emptyList(), Collections.emptyList()),
                result("p/B.java", Collections.emptyList(), Collections.emptyList()));
        try {
            assertThrows(IllegalStateException.class, () -> filter().filterWithDecisions("CVE-2016-6814", "description", null,
                    Collections.emptyMap(), results, Arrays.asList(change("p/A.java", repeated("x", 300 * 1024)),
                            change("p/B.java", repeated("x", 300 * 1024)))));
            assertTrue(Thread.currentThread().isInterrupted());
            verify(client, times(1)).chat(any());
        } finally {
            Thread.interrupted();
        }
    }

    private LlmResponse reply(LlmRequest request, boolean onlySecurity) throws Exception {
        String text = request.getMessages().get(0).getTextContent();
        JsonNode prompt = mapper.readTree(text);
        int diffBytes = 0;
        for (JsonNode file : prompt.path("files")) diffBytes += Utf8Text.bytes(file.path("diff").asText());
        assertTrue(diffBytes <= MAX_DIFF_BYTES || prompt.path("files").size() == 1,
                "Oversized diffs must occupy a request of their own");
        prompts.add(prompt);
        Map<String, Boolean> relevance = new LinkedHashMap<>();
        for (JsonNode file : prompt.path("files")) relevance.merge(file.path("fileName").asText(),
                !onlySecurity || file.path("diff").asText().contains("allowlisted"), (a, b) -> a || b);
        ArrayNode files = mapper.createArrayNode();
        for (Map.Entry<String, Boolean> entry : relevance.entrySet()) {
            ObjectNode file = files.addObject();
            file.put("fileName", entry.getKey()); file.put("relevant", entry.getValue());
            file.put("causal", entry.getValue()); file.put("layer", entry.getValue() ? "root_cause" : "noise");
            if (onlySecurity && entry.getValue()) file.putArray("keepMethods").add("guardAtTail");
        }
        return new LlmResponse(mapper.createObjectNode().set("files", files).toString(), 0, 0, "test", "stop");
    }

    private AnalysisRelevanceFilter filter() {
        return new AnalysisRelevanceFilter(client, mapper, new AnalysisLayerClassifier(), new PromptRegistry());
    }
    private String repeated(String text, int count) {
        return String.join("", Collections.nCopies(count, text));
    }
    private CodeAnalysisResult result(String path, List<CodeAnalysisResult.MethodAnalysis> methods, List<String> calls) {
        return new CodeAnalysisResult(path, "modified", null, null, methods, Collections.emptyList(), calls);
    }
    private CodeAnalysisResult.MethodAnalysis method(String name, String id) {
        return new CodeAnalysisResult.MethodAnalysis(name, "public void " + name + "()", "", "", Collections.emptyList(), id, "p.File");
    }
    private JavaFileChange change(String path, String diff) {
        return new JavaFileChange(path, "modified", diff, "", "", new LinkedHashSet<>());
    }
}
