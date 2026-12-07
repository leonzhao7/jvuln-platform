package com.jvuln.patcher.strategy;

import com.jvuln.llm.util.HttpUtil;
import com.jvuln.patcher.strategy.LocateStrategy.PatchResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MavenSourceDiffStrategyTest {
    private static final String CVE_ID = "CVE-2019-20444";
    private static final String ARTIFACT_PATH = "/maven2/io/netty/netty-codec-http/";
    private static final String JAVA_PATH = "io/netty/handler/codec/http/HttpObjectDecoder.java";

    private final List<String> requests = new ArrayList<>();
    private final Map<String, byte[]> sources = new LinkedHashMap<>();
    private List<String> versions;
    private HttpStatus metadataStatus = HttpStatus.OK;
    private HttpStatus advisoryStatus = HttpStatus.OK;
    private MavenSourceDiffStrategy strategy;

    @BeforeEach
    void setUp() throws Exception {
        publishVersions("4.1.43.Final", "4.1.44.Final");
        HttpUtil http = mock(HttpUtil.class);
        HttpUtil.Client client = HttpUtil.fixed(1000, 1000, 1000, 0)
                .client(builder -> builder.exchangeFunction(this::mavenResponse));
        when(http.client(any())).thenReturn(client);
        strategy = new MavenSourceDiffStrategy(http);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.1.44", "4.1.44.Final"})
    void downloadsPublishedFinalVersionsAndGeneratesDiff(String fixedVersion) throws Exception {
        assertPatch(locate(fixedVersion), "4.1.43.Final", "4.1.44.Final");
        assertTrue(requests.stream().noneMatch(request -> request.contains("/4.1.44/")));
        assertTrue(requests.stream().noneMatch(request -> request.contains("/4.1.43/")));
    }

    @Test
    void exactPublishedVersionTakesPriorityOverFinalAlias() throws Exception {
        publishVersions("4.1.43.Final", "4.1.44.Final", "4.1.43", "4.1.44");

        assertPatch(locate("4.1.44"), "4.1.43", "4.1.44");
        assertTrue(requests.stream().noneMatch(request -> request.contains(".Final/")));
    }

    @Test void resolvesTheAffectedComponentsRepositoryFromItsOwnPom() throws Exception {
        sources.put(ARTIFACT_PATH + "4.1.44.Final/netty-codec-http-4.1.44.Final.pom",
                ("<project><url>https://github.com/advisories/GHSA-example</url><scm>"
                + "<connection>scm:git:https://github.com/netty/netty.git</connection></scm></project>").getBytes(StandardCharsets.UTF_8));
        assertEquals("https://github.com/netty/netty", strategy.resolveSourceRepository("io.netty", "netty-codec-http", "4.1.44"));
        assertTrue(requests.stream().noneMatch(request -> request.contains("-sources.jar")));
    }

    @Test
    void missingCoordinatesResolveOsvAliasBeforeArtifactNameSearch() throws Exception {
        PatchResult patch = strategy.locateByArtifact(CVE_ID, "", "netty", "4.1.44")
                .orElseThrow(() -> new AssertionError("Cached repository name was not resolved"));

        assertPatch(patch, "4.1.43.Final", "4.1.44.Final");
        assertTrue(requests.contains("GET /v1/vulns/GHSA-cqqj-4p63-rrmm"));
        assertTrue(requests.stream().noneMatch(request -> request.contains("/solrsearch/")));
    }

    @Test
    void invalidCoordinatesFallBackToTheAdvisoryMavenPackage() throws Exception {
        PatchResult patch = strategy.locateByArtifact(CVE_ID, "io.netty", "netty", "4.1.44")
                .orElseThrow(() -> new AssertionError("Invalid Maven artifact was not corrected"));

        assertPatch(patch, "4.1.43.Final", "4.1.44.Final");
    }

    @Test
    void ambiguousArtifactNamesDoNotSelectAnUnrelatedMavenGroup() throws Exception {
        advisoryStatus = HttpStatus.NOT_FOUND;

        assertTrue(!strategy.locateByArtifact(CVE_ID, "", "netty", "4.1.44").isPresent());
        assertTrue(requests.stream().noneMatch(request -> request.contains("/host/anzo/")));
    }

    @ParameterizedTest
    @CsvSource({"< 4.1.44, 4.1.44.Final", "<= 4.1.43, 4.1.44.Final"})
    void affectedRangeResolvesToPublishedFixedVersion(String affectedTo, String expected) throws Exception {
        String fixedVersion = strategy.inferFixedVersion("io.netty", "netty-codec-http", affectedTo);

        assertEquals(expected, fixedVersion);
        assertPatch(locate(fixedVersion), "4.1.43.Final", "4.1.44.Final");
    }

    @Test
    void doesNotUsePrereleasesAsFinalAliases() throws Exception {
        publishVersions("4.1.43.Final", "4.1.44.Beta1");

        assertTrue(!strategy.locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "4.1.44").isPresent());
        assertTrue(requests.stream().noneMatch(request -> request.contains(".Beta1/")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".Final"})
    void metadataFailureDoesNotGuessAnOldComparisonVersion(String suffix) throws Exception {
        publishVersions("4.1.43" + suffix, "4.1.44" + suffix);
        metadataStatus = HttpStatus.SERVICE_UNAVAILABLE;

        assertTrue(!strategy.locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", "4.1.40", "4.1.44" + suffix).isPresent());
        assertTrue(requests.stream().noneMatch(request -> request.contains("-sources.jar")));
    }

    @Test void anEarlyAffectedHintCannotWidenTheReleaseComparison() throws Exception {
        publishVersions("2.4.3", "2.4.7", "2.4.8", "2.5.0");
        PatchResult patch = strategy.locateByArtifact("CVE-2016-6814", "io.netty", "netty-codec-http", "2.4.3", "2.4.8")
                .orElseThrow(() -> new AssertionError("No adjacent release comparison found"));
        assertPatch(patch, "2.4.7", "2.4.8");
        assertTrue(requests.stream().noneMatch(request -> request.contains("/2.4.3/")));
    }

    @Test
    void unavailableMetadataDoesNotInventFinalVersion() {
        metadataStatus = HttpStatus.SERVICE_UNAVAILABLE;

        assertEquals("4.1.44", strategy.inferFixedVersion("io.netty", "netty-codec-http", "< 4.1.44"));
        assertNull(strategy.inferFixedVersion("io.netty", "netty-codec-http", "<= 4.1.43"));
    }

    private PatchResult locate(String fixedVersion) throws Exception {
        return strategy.locateByArtifact(CVE_ID, "io.netty", "netty-codec-http", fixedVersion)
                .orElseThrow(() -> new AssertionError("No source diff found for " + fixedVersion));
    }

    private void assertPatch(PatchResult patch, String previousVersion, String fixedVersion) {
        assertNull(patch.getCommitHash());
        assertNull(patch.getCommitUrl());
        assertEquals(previousVersion, patch.getSources().before.version);
        assertEquals(fixedVersion, patch.getSources().after.version);
        assertTrue(patch.getCommitMessage().contains(previousVersion));
        assertTrue(patch.getRawDiff().contains("diff --git a/" + JAVA_PATH + " b/" + JAVA_PATH));
        assertTrue(patch.getRawDiff().contains("@@"));
        assertTrue(requests.contains("GET " + sourcePath(previousVersion)));
        assertTrue(requests.contains("GET " + sourcePath(fixedVersion)));
    }

    private void publishVersions(String... publishedVersions) throws Exception {
        versions = Arrays.asList(publishedVersions);
        sources.clear();
        for (int i = 0; i < publishedVersions.length; i++) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry(JAVA_PATH));
                zip.write(("class HttpObjectDecoder { int value = " + i + "; }\n")
                        .getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            sources.put(sourcePath(publishedVersions[i]), bytes.toByteArray());
        }
    }

    private String sourcePath(String version) {
        return ARTIFACT_PATH + version + "/netty-codec-http-" + version + "-sources.jar";
    }

    private Mono<ClientResponse> mavenResponse(ClientRequest request) {
        String path = request.url().getPath();
        requests.add(request.method().name() + " " + path);
        if (("/v1/vulns/" + CVE_ID).equals(path)) {
            return Mono.just(ClientResponse.create(advisoryStatus).body("{\"id\":\"" + CVE_ID
                    + "\",\"aliases\":[\"GHSA-cqqj-4p63-rrmm\"]}").build());
        }
        if ("/v1/vulns/GHSA-cqqj-4p63-rrmm".equals(path)) {
            return Mono.just(ClientResponse.create(HttpStatus.OK).body(
                    "{\"id\":\"GHSA-cqqj-4p63-rrmm\",\"aliases\":[\"" + CVE_ID + "\"],"
                    + "\"affected\":[{\"package\":{\"ecosystem\":\"Maven\","
                    + "\"name\":\"io.netty:netty-codec-http\"}}]}").build());
        }
        if ("/solrsearch/select".equals(path)) {
            return Mono.just(ClientResponse.create(HttpStatus.OK).body("{\"response\":{\"docs\":["
                    + "{\"g\":\"host.anzo\",\"a\":\"netty\"},{\"g\":\"org.jboss.netty\",\"a\":\"netty\"}]}}").build());
        }
        if ((ARTIFACT_PATH + "maven-metadata.xml").equals(path)) {
            StringBuilder xml = new StringBuilder("<metadata><versioning><versions>");
            for (String version : versions) {
                xml.append("<version>").append(version).append("</version>");
            }
            xml.append("</versions></versioning></metadata>");
            return Mono.just(ClientResponse.create(metadataStatus).body(xml.toString()).build());
        }
        byte[] bytes = sources.get(path);
        if (bytes == null) {
            return Mono.just(ClientResponse.create(HttpStatus.NOT_FOUND).build());
        }
        return Mono.just(ClientResponse.create(HttpStatus.OK)
                .body(Flux.just(new DefaultDataBufferFactory().wrap(bytes))).build());
    }
}
