package com.jvuln.patcher.strategy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.patcher.strategy.LocateStrategy.PatchResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GhsaCommitStrategyTest {
    private static final String CVE = "CVE-2021-36163";
    private static final String REPO = "https://github.com/apache/dubbo";
    private static final String PULL_URL = REPO + "/pull/8238";
    private static final String PULL_API = "/repos/apache/dubbo/pulls/8238";
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String JSON = "application/vnd.github+json";
    private static final String DIFF = "application/vnd.github.diff";
    private static final String JAVA_DIFF = "diff --git a/Example.java b/Example.java\n"
            + "--- a/Example.java\n+++ b/Example.java\n@@ -1 +1 @@\n"
            + "-class Example {}\n+public class Example {}\n";

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, String> responses = new HashMap<>();
    private final List<String> unexpectedRequests = new ArrayList<>();
    private GhsaCommitStrategy strategy;

    @BeforeEach
    void setUp() {
        HttpUtil http = mock(HttpUtil.class);
        HttpUtil fixed = HttpUtil.fixed(1000, 1000, 1000, 0);
        when(http.client(any())).thenAnswer(invocation -> {
            Consumer<WebClient.Builder> customize = invocation.getArgument(0);
            return fixed.client(builder -> {
                customize.accept(builder);
                builder.exchangeFunction(request -> {
                    URI uri = request.url();
                    String path = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
                    String key = path + " " + request.headers().getFirst("Accept");
                    String body = responses.remove(key);
                    if (body == null) {
                        unexpectedRequests.add(key);
                    }
                    if (body == null || body.isEmpty()) {
                        return Mono.just(ClientResponse.create(HttpStatus.NOT_FOUND).build());
                    }
                    return Mono.just(ClientResponse.create(HttpStatus.OK).body(body).build());
                });
            });
        });
        strategy = new GhsaCommitStrategy("", http);
    }

    @AfterEach
    void verifyRequests() {
        assertEquals(Collections.emptyList(), unexpectedRequests);
        assertEquals(Collections.emptySet(), responses.keySet());
    }

    @Test
    void locatesMergedUpstreamPullRequestFromAdvisory() throws Exception {
        advisory(REPO, PULL_URL, REPO + "/releases/tag/dubbo-2.7.13");
        pull(PULL_API, true, "apache/dubbo");
        respond(PULL_API, DIFF, JAVA_DIFF);

        PatchResult result = strategy.locate(CVE, null, Collections.emptyList()).get();

        assertEquals(PULL_URL, result.getCommitUrl());
        assertEquals(SHA, result.getCommitHash());
        assertEquals("Upstream fix", result.getCommitMessage());
        assertEquals(JAVA_DIFF, result.getRawDiff());
    }

    @Test
    void prefersExplicitCommitOverPullRequest() throws Exception {
        String commit = REPO + "/commit/" + SHA;
        advisory(REPO, PULL_URL, commit);
        respond("/repos/apache/dubbo/commits/" + SHA, DIFF, JAVA_DIFF);

        PatchResult result = strategy.locate(CVE, REPO, Collections.emptyList()).get();

        assertEquals(commit, result.getCommitUrl());
    }

    @Test
    void ignoresUnrelatedAndUnmergedPullRequests() throws Exception {
        advisory(REPO, "https://github.com/other/dubbo/pull/10",
                "https://other.example/github.com/apache/dubbo/pull/11", PULL_URL);
        pull(PULL_API, false, "apache/dubbo");

        assertFalse(strategy.locate(CVE, REPO, Collections.emptyList()).isPresent());
    }

    @Test
    void continuesAfterUnavailableOrDocumentationOnlyPullRequests() throws Exception {
        advisory(null, REPO + "/pull/10", REPO + "/pull/11", PULL_URL);
        respond("/repos/apache/dubbo/pulls/10", JSON, "");
        pull("/repos/apache/dubbo/pulls/11", true, "apache/dubbo");
        respond("/repos/apache/dubbo/pulls/11", DIFF, JAVA_DIFF.replace("Example.java", "README.md"));
        pull(PULL_API, true, "apache/dubbo");
        respond(PULL_API, DIFF, JAVA_DIFF);

        PatchResult result = strategy.locate(CVE, REPO + ".git", Collections.emptyList()).get();

        assertEquals(PULL_URL, result.getCommitUrl());
    }

    private void advisory(String repo, String... urls) {
        ObjectNode advisory = mapper.createObjectNode().put("source_code_location", repo);
        for (String url : urls) advisory.withArray("references").add(url);
        respond("/advisories?cve_id=" + CVE, JSON, mapper.createArrayNode().add(advisory).toString());
    }

    private void pull(String path, boolean merged, String repo) {
        ObjectNode pull = mapper.createObjectNode().put("merged", merged)
                .put("merge_commit_sha", SHA).put("title", "Upstream fix");
        pull.putObject("base").putObject("repo").put("full_name", repo);
        respond(path, JSON, pull.toString());
    }

    private void respond(String path, String mediaType, String body) {
        responses.put(path + " " + mediaType, body);
    }
}
