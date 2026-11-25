package com.jvuln.collector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.store.model.CveIntelligence;
import com.jvuln.store.model.EvidenceResult;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkContentAnalyzerTest {

    @Test
    void sendsOnlyNonAdvisoryAndNonOtherContentAndParsesCodeClues() {
        CapturingLlm llm = new CapturingLlm("{\"affectedClasses\":[\"a.Vulnerable\"],"
                + "\"affectedFiles\":[\"src/main/java/a/Vulnerable.java\"],"
                + "\"exploitIdea\":\"send crafted input\","
                + "\"exploitSteps\":[\"reach parser\",\"trigger sink\"]}");
        LinkContentAnalyzer analyzer = new LinkContentAnalyzer(llm, new PromptRegistry(),
                new ObjectMapper());
        CveIntelligence.Article advisory = article("advisory", "https://example/advisory");
        CveIntelligence.Article patch = article("patch", "https://example/patch");
        CveIntelligence.Article other = article("other", "https://example/other");
        List<EvidenceResult> contents = Arrays.asList(
                evidence("https://example/patch", "patch source code"),
                evidence("https://example/advisory", "advisory text"),
                evidence("https://example/other", "generic text"));

        CveIntelligence.ReferenceAnalysis result = analyzer.analyze("CVE-1", "desc",
                Arrays.asList(advisory, patch, other), contents);

        assertEquals(Collections.singletonList("a.Vulnerable"), result.getAffectedClasses());
        assertEquals("send crafted input", result.getExploitIdea());
        assertEquals(1, llm.calls);
        assertTrue(llm.prompt.contains("patch source code"));
        assertFalse(llm.prompt.contains("advisory text"));
        assertFalse(llm.prompt.contains("generic text"));
    }

    @Test
    void acceptsEmptyOutputWhenNoCodeEvidenceExists() {
        CapturingLlm llm = new CapturingLlm("{}");
        LinkContentAnalyzer analyzer = new LinkContentAnalyzer(llm, new PromptRegistry(),
                new ObjectMapper());
        CveIntelligence.ReferenceAnalysis result = analyzer.analyze("CVE-1", "desc",
                Collections.singletonList(article("advisory", "https://example/advisory")),
                Collections.emptyList());
        assertTrue(result.getAffectedClasses().isEmpty());
        assertEquals(0, llm.calls);
    }

    private CveIntelligence.Article article(String category, String url) {
        return new CveIntelligence.Article("title", url, "NVD", "summary", category);
    }

    private EvidenceResult evidence(String url, String content) {
        return new EvidenceResult("id-" + url, EvidenceResult.Kind.PATCH, "NVD", "title",
                url, EvidenceResult.FetchStatus.SUCCESS, content, "");
    }

    private static class CapturingLlm implements LlmClient {
        private final String response;
        private String prompt = "";
        private int calls;

        private CapturingLlm(String response) {
            this.response = response;
        }

        @Override
        public LlmResponse chat(LlmRequest request) {
            calls++;
            prompt = request.getMessages().get(0).getTextContent();
            return new LlmResponse(response, 0, 0, "test", "stop");
        }

        @Override
        public Flux<String> chatStream(LlmRequest request) {
            return Flux.error(new UnsupportedOperationException());
        }
    }
}
