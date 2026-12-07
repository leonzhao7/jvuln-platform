package com.jvuln.patcher.strategy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.patcher.strategy.AiPatchSearchStrategy.AiPatchOutcome;
import com.jvuln.patcher.strategy.LocateStrategy.PatchResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AiPatchSearchStrategyTest {
    private static final String CVE_ID = "CVE-2019-20444";
    private static final String HEURISTIC_SHA = "84530fa81e12dcd1d42310bb20c1385cb44128d8";
    private static final String FIX_SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String DIFF = "diff --git a/HttpObjectDecoder.java b/HttpObjectDecoder.java\n";
    private static final String DESCRIPTION =
            "HttpObjectDecoder allows an HTTP header that lacks a colon before 4.1.44.";

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> searches = new ArrayList<>();
    private final List<String> fetchedDiffs = new ArrayList<>();
    private LlmClient llmClient;
    private MavenSourceDiffStrategy mavenStrategy;
    private AiPatchSearchStrategy strategy;

    @BeforeEach
    void setUp() {
        llmClient = mock(LlmClient.class);
        mavenStrategy = mock(MavenSourceDiffStrategy.class);
        HttpUtil http = mock(HttpUtil.class);
        HttpUtil.Client client = HttpUtil.fixed(1000, 1000, 1000, 0).client(builder -> builder
                .baseUrl("https://api.github.com").exchangeFunction(this::githubResponse));
        when(http.client(eq(true), any())).thenReturn(client);
        strategy = new AiPatchSearchStrategy(llmClient, mavenStrategy,
                mock(PromptRegistry.class), "", http);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"selectedSha\":null,\"confidence\":\"medium\",\"reasoning\":\"None is the fix\"}",
            "{\"selectedSha\":\"null\"}",
            "```json\n{\"selectedSha\":null}\n```"
    })
    void explicitRejectionSkipsHeuristicsAndReachesCorrectedVersionDiff(String selection) throws Exception {
        stubSelection(selection);
        PatchResult versionPatch = new PatchResult("maven-central/io.netty/netty-codec-http/4.1.44.Final",
                "4.1.44.Final", "Version diff", DIFF);
        when(mavenStrategy.locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "< 4.1.44", "4.1.44.Final"))
                .thenReturn(Optional.of(versionPatch));

        AiPatchOutcome outcome = locate();

        assertSame(versionPatch, outcome.getPatchResult());
        assertEquals("4.1.44.Final", outcome.getEnrichment().getFixedVersion());
        assertTrue(fetchedDiffs.isEmpty(), "Rejected candidates must not have their diffs fetched");
        verify(mavenStrategy).locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "< 4.1.44", "4.1.44.Final");
    }

    @Test
    void explicitRejectionContinuesToTheNextSearchTerm() {
        when(llmClient.chat(any())).thenReturn(
                response(hints(Arrays.asList("HttpObjectDecoder", "colon"))),
                response("{\"selectedSha\":null}"),
                response("{\"selectedSha\":\"" + FIX_SHA + "\"}"));

        AiPatchOutcome outcome = locate();

        assertEquals(FIX_SHA, outcome.getPatchResult().getCommitHash());
        assertEquals(2, searches.size());
        assertTrue(searches.get(1).startsWith("q=colon"));
        assertEquals(Collections.singletonList(FIX_SHA), fetchedDiffs);
        verifyNoInteractions(mavenStrategy);
    }

    @Test
    void rejectionWithNoVersionDiffKeepsTheEnrichmentWithoutInventingAPatch() throws Exception {
        stubSelection("{\"selectedSha\":null}");

        AiPatchOutcome outcome = locate();

        assertNull(outcome.getPatchResult());
        assertEquals("4.1.44.Final", outcome.getEnrichment().getFixedVersion());
        assertTrue(fetchedDiffs.isEmpty());
        verify(mavenStrategy).locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "< 4.1.44", "4.1.44.Final");
    }

    @Test
    void correctedCoordinatesRetryMavenEvenWhenFixedVersionIsUnchanged() throws Exception {
        ObjectNode correctedHints = (ObjectNode) mapper.readTree(hints(Collections.emptyList()));
        correctedHints.put("fixedVersion", "4.1.44");
        when(llmClient.chat(any())).thenReturn(response(correctedHints.toString()));
        PatchResult versionPatch = new PatchResult("maven-central/io.netty/netty-codec-http/4.1.44.Final",
                "4.1.44.Final", "Version diff", DIFF);
        when(mavenStrategy.locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "< 4.1.44", "4.1.44"))
                .thenReturn(Optional.of(versionPatch));

        AiPatchOutcome outcome = strategy.locateWithAiHints(CVE_ID, "https://github.com/netty/netty",
                "", "netty", DESCRIPTION, "< 4.1.44", "4.1.44", Collections.emptyList(), "{}")
                .orElseThrow(() -> new AssertionError("No AI outcome"));

        assertSame(versionPatch, outcome.getPatchResult());
        verify(mavenStrategy).locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "< 4.1.44", "4.1.44");
    }

    @Test
    void unchangedCoordinatesAndVersionDoNotRepeatMaven() throws Exception {
        ObjectNode unchangedHints = (ObjectNode) mapper.readTree(hints(Collections.emptyList()));
        unchangedHints.put("fixedVersion", "4.1.44");
        when(llmClient.chat(any())).thenReturn(response(unchangedHints.toString()));

        assertNull(locate().getPatchResult());
        verifyNoInteractions(mavenStrategy);
    }

    @ParameterizedTest
    @ValueSource(strings = {FIX_SHA, "0123456"})
    void validAiSelectionWinsOverTheHigherScoringHeuristicCandidate(String selectedSha) {
        stubSelection("{\"selectedSha\":\"" + selectedSha + "\"}");

        AiPatchOutcome outcome = locate();

        assertEquals(FIX_SHA, outcome.getPatchResult().getCommitHash());
        assertEquals(Collections.singletonList(FIX_SHA), fetchedDiffs);
        verifyNoInteractions(mavenStrategy);
    }

    @Test
    void failedAiCallStillUsesHeuristics() {
        when(llmClient.chat(any())).thenReturn(response(hints(Collections.singletonList("HttpObjectDecoder"))))
                .thenThrow(new IllegalStateException("LLM unavailable"));

        assertHeuristicPatch(locate());
    }

    @Test
    void absentAiResponseStillUsesHeuristics() {
        when(llmClient.chat(any())).thenReturn(response(hints(Collections.singletonList("HttpObjectDecoder"))))
                .thenReturn(null);

        assertHeuristicPatch(locate());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "", "   ", "not JSON", "{}", "null", "{\"selectedSha\":\"\"}",
            "{\"selectedSha\":false}", "{\"selectedSha\":[]}",
            "{\"selectedSha\":\"deadbeef00112233445566778899aabbccddeeff\"}"
    })
    void unusableAiOutputStillUsesHeuristics(String selection) {
        stubSelection(selection);

        assertHeuristicPatch(locate());
    }

    private void stubSelection(String selection) {
        when(llmClient.chat(any())).thenReturn(
                response(hints(Collections.singletonList("HttpObjectDecoder"))), response(selection));
    }

    private AiPatchOutcome locate() {
        return strategy.locateWithAiHints(CVE_ID, "https://github.com/netty/netty",
                "io.netty", "netty-codec-http", DESCRIPTION, "< 4.1.44", "4.1.44",
                Collections.emptyList(), "{}").orElseThrow(() -> new AssertionError("No AI outcome"));
    }

    private void assertHeuristicPatch(AiPatchOutcome outcome) {
        assertEquals(HEURISTIC_SHA, outcome.getPatchResult().getCommitHash());
        assertEquals(Collections.singletonList(HEURISTIC_SHA), fetchedDiffs);
        verifyNoInteractions(mavenStrategy);
    }

    private String hints(List<String> terms) {
        ObjectNode hints = mapper.createObjectNode();
        hints.put("sourceRepo", "https://github.com/netty/netty");
        hints.put("groupId", "io.netty");
        hints.put("artifactId", "netty-codec-http");
        hints.put("affectedTo", "< 4.1.44");
        hints.put("fixedVersion", "4.1.44.Final");
        hints.set("commitSearchTerms", mapper.valueToTree(terms));
        return hints.toString();
    }

    private LlmResponse response(String content) {
        return new LlmResponse(content, 0, 0, "test-model", "stop");
    }

    private Mono<ClientResponse> githubResponse(ClientRequest request) {
        String path = request.url().getPath();
        String body;
        if ("/repos/netty/netty".equals(path)) {
            body = "{\"full_name\":\"netty/netty\"}";
        } else if ("/search/commits".equals(path)) {
            searches.add(request.url().getRawQuery());
            ArrayNode items = mapper.createArrayNode();
            for (String sha : Arrays.asList(HEURISTIC_SHA, FIX_SHA)) {
                items.addObject().put("sha", sha);
            }
            body = mapper.createObjectNode().set("items", items).toString();
        } else if (path.startsWith("/repos/netty/netty/commits/")) {
            String sha = path.substring(path.lastIndexOf('/') + 1);
            if ("application/vnd.github.diff".equals(request.headers().getFirst("Accept"))) {
                fetchedDiffs.add(sha);
                body = DIFF;
            } else {
                ObjectNode metadata = mapper.createObjectNode();
                metadata.putObject("commit").put("message", HEURISTIC_SHA.equals(sha)
                        ? "Bring Transfer-Encoding/Content-Length in line with RFC 9112 for HTTP/1.1"
                        : "Reject HTTP headers without a colon");
                metadata.putArray("files").addObject().put("filename",
                        "codec-http/src/main/java/io/netty/handler/codec/http/HttpObjectDecoder.java");
                body = metadata.toString();
            }
        } else {
            return Mono.error(new AssertionError("Unexpected GitHub request: " + request.url()));
        }
        return Mono.just(ClientResponse.create(HttpStatus.OK).header("Content-Type", "application/json")
                .body(body).build());
    }
}
