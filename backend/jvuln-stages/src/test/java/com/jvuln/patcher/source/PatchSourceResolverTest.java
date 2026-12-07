package com.jvuln.patcher.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.patcher.strategy.LocateStrategy.PatchResult;
import com.jvuln.patcher.strategy.MavenSourceDiffStrategy;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.util.SourceSnapshots;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PatchSourceResolverTest {
    private static final String BEFORE = "1111111111111111111111111111111111111111";
    private static final String AFTER = "2222222222222222222222222222222222222222";
    private static final String CVE = "CVE-2026-12345";
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, byte[]> responses = new HashMap<>();
    private final List<String> requests = new ArrayList<>();
    private PatchSourceResolver resolver;
    private PipelineContext ctx;

    @BeforeEach void setup() throws Exception {
        HttpUtil http = mock(HttpUtil.class);
        HttpUtil.Client client = HttpUtil.fixed(1000, 1000, 1000, 0).client(builder -> builder.exchangeFunction(this::response));
        when(http.client(any())).thenReturn(client);
        when(http.client(eq(true), any())).thenReturn(client);
        resolver = new PatchSourceResolver(new MavenSourceDiffStrategy(http), http, mapper, "");
        WorkspaceManager workspace = new WorkspaceManager(directory.toString(), mapper);
        ctx = new PipelineContext(CVE, workspace.initCveWorkspace(CVE), null, workspace);
    }

    @Test void commitBranchDownloadsImmutableParentAndFixedSourcesAndRebuildsMatchingDiff() throws Exception {
        json("/repos/acme/demo/commits/" + AFTER, "{\"sha\":\"" + AFTER + "\",\"parents\":[{\"sha\":\"" + BEFORE + "\"}]}");
        githubSources();
        PatchResult patch = new PatchResult("https://github.com/acme/demo/commit/" + AFTER, AFTER, "fix", "untrusted stale diff");
        PatchSourceResolver.Resolution result = resolver.acquire(ctx, patch, mapper.createObjectNode(), null);
        assertEquals("github-commit", result.snapshots.archives.origin);
        assertTrue(result.patch.getRawDiff().contains("diff --git a/p/C.java b/p/C.java"));
        assertTrue(new String(Files.readAllBytes(result.snapshots.before.resolve("p/C.java")), StandardCharsets.UTF_8).contains("dangerous"));
        assertTrue(new String(Files.readAllBytes(result.snapshots.after.resolve("p/C.java")), StandardCharsets.UTF_8).contains("safe"));
        assertTrue(requests.stream().noneMatch(url -> url.contains("/main") || url.contains("/master")));
    }

    @Test void noDedicatedCommitFallsBackToPublishedBeforeAndAfterSources() throws Exception {
        mavenSources();
        PatchSourceResolver.Resolution result = resolver.acquire(ctx, null, intelligence(), null);
        assertEquals("maven-source-fallback", result.patch.getStrategyName());
        assertEquals("1.0", result.snapshots.archives.before.version);
        assertEquals("1.1", result.snapshots.archives.after.version);
        assertTrue(SourceSnapshots.retained(ctx.getWorkspacePath()));
    }

    @Test void unavailableCommitArchiveStillFallsBackToVersionSources() throws Exception {
        mavenSources();
        PatchResult patch = new PatchResult("https://github.com/acme/demo/commit/" + AFTER, AFTER, "fix", "diff");
        PatchSourceResolver.Resolution result = resolver.acquire(ctx, patch, intelligence(), null);
        assertEquals("maven-versions", result.snapshots.archives.origin);
    }

    @Test void missingVersionHintsAreRecoveredFromAdvisoryRanges() throws Exception {
        mavenSources();
        json("/v1/vulns/" + CVE, "{\"affected\":[{\"package\":{\"ecosystem\":\"Maven\",\"name\":\"org.demo:demo\"},"
                + "\"versions\":[\"1.0\"],\"ranges\":[{\"type\":\"ECOSYSTEM\",\"events\":[{\"introduced\":\"0\"},{\"fixed\":\"1.1\"}]}]}]}");
        PatchSourceResolver.Resolution result = resolver.acquire(ctx, null, mapper.createObjectNode(), null);
        assertEquals("1.0", result.snapshots.archives.before.version);
        assertEquals("1.1", result.snapshots.archives.after.version);
    }

    @Test void unavailableMavenSourcesFallBackToMatchingUpstreamReleaseTags() throws Exception {
        json("/repos/acme/demo/tags", "[{\"name\":\"v1.1\",\"commit\":{\"sha\":\"" + AFTER + "\"}},"
                + "{\"name\":\"v1.0\",\"commit\":{\"sha\":\"" + BEFORE + "\"}}]");
        githubSources();
        ObjectNode intel = intelligence().put("sourceRepo", "https://github.com/acme/demo");
        PatchSourceResolver.Resolution result = resolver.acquire(ctx, null, intel, null);
        assertEquals("github-release-tags", result.snapshots.archives.origin);
        assertNull(result.patch.getCommitHash());
        assertNull(result.patch.getCommitUrl());
        assertEquals(BEFORE, result.snapshots.archives.before.revision);
        assertEquals("1.1", result.snapshots.archives.after.version);
    }

    @Test void stopsRatherThanAcceptingADiffWhenBothSourceRoutesFail() {
        PatchResult patch = new PatchResult("https://github.com/acme/demo/commit/" + AFTER, AFTER, "fix", "diff --git a/C.java b/C.java");
        Exception error = assertThrows(Exception.class, () -> resolver.acquire(ctx, patch, intelligence(), null));
        assertTrue(error.getMessage().contains("Stage 2 stopped"));
        assertFalse(Files.exists(ctx.getWorkspacePath().resolve("patches/source-manifest.json")));
    }

    private ObjectNode intelligence() {
        ObjectNode intel = mapper.createObjectNode().put("fixedVersion", "1.1");
        intel.putObject("artifact").put("groupId", "org.demo").put("artifactId", "demo");
        intel.putObject("affectedVersions").put("to", "1.0");
        return intel;
    }
    private void mavenSources() throws Exception {
        json("/maven2/org/demo/demo/maven-metadata.xml", "<metadata><versioning><versions><version>1.0</version><version>1.1</version></versions></versioning></metadata>");
        responses.put("/maven2/org/demo/demo/1.0/demo-1.0-sources.jar", archive("p/C.java", "dangerous"));
        responses.put("/maven2/org/demo/demo/1.1/demo-1.1-sources.jar", archive("p/C.java", "safe"));
    }
    private void githubSources() throws Exception {
        responses.put("/acme/demo/zip/" + BEFORE, archive("demo-" + BEFORE + "/p/C.java", "dangerous"));
        responses.put("/acme/demo/zip/" + AFTER, archive("demo-" + AFTER + "/p/C.java", "safe"));
    }
    private byte[] archive(String name, String call) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(("package p; class C { void run() { " + call + "(); } void dangerous() {} void safe() {} }\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }
    private void json(String path, String text) { responses.put(path, text.getBytes(StandardCharsets.UTF_8)); }
    private Mono<ClientResponse> response(ClientRequest request) {
        String path = request.url().getPath(); requests.add(request.method() + " " + request.url());
        byte[] bytes = responses.get(path);
        if (bytes == null) return Mono.just(ClientResponse.create(HttpStatus.NOT_FOUND).build());
        return Mono.just(ClientResponse.create(HttpStatus.OK).body(Flux.just(new DefaultDataBufferFactory().wrap(bytes))).build());
    }
}
