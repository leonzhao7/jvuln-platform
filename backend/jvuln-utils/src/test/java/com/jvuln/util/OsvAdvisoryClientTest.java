package com.jvuln.util;

import com.jvuln.llm.util.HttpUtil;
import com.jvuln.store.model.CveIntelligence.MavenCoordinate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OsvAdvisoryClientTest {
    private static final String CVE = "CVE-2019-20444";
    private static final String GHSA = "GHSA-cqqj-4p63-rrmm";
    private static final String PRIMARY = "{\"id\":\"" + CVE + "\",\"aliases\":[\"" + GHSA + "\"]}";
    private static final String MAVEN = "{\"id\":\"" + GHSA + "\",\"aliases\":[\"" + CVE + "\"],"
            + "\"affected\":[{\"package\":{\"ecosystem\":\"Maven\",\"name\":\"io.netty:netty-codec-http\"}}]}";

    private final Map<String, String> payloads = new LinkedHashMap<>();
    private final Map<String, HttpStatus> statuses = new LinkedHashMap<>();
    private final List<String> requests = new ArrayList<>();
    private OsvAdvisoryClient client;

    @BeforeEach
    void setUp() {
        payloads.put(CVE, PRIMARY);
        payloads.put(GHSA, MAVEN);
        HttpUtil http = mock(HttpUtil.class);
        HttpUtil.Client transport = HttpUtil.fixed(1000, 1000, 1000, 0)
                .client(builder -> builder.exchangeFunction(this::response));
        when(http.client(any())).thenReturn(transport);
        client = new OsvAdvisoryClient(http);
    }

    @Test
    void verifiedGhsaAliasProvidesMavenCoordinates() throws Exception {
        MavenCoordinate coordinate = client.resolveMavenCoordinate(CVE)
                .orElseThrow(() -> new AssertionError("No Maven coordinate"));

        assertEquals("io.netty", coordinate.getGroupId());
        assertEquals("netty-codec-http", coordinate.getArtifactId());
        assertEquals(Arrays.asList(CVE, GHSA), requests);
    }

    @Test
    void existingMavenRecordDoesNotFetchAliases() {
        payloads.put(CVE, MAVEN);

        assertEquals(MAVEN, client.fetch(CVE));
        assertEquals(Arrays.asList(CVE), requests);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404, 500})
    void failedAliasRetainsOriginalSourcePayload(int status) {
        statuses.put(GHSA, HttpStatus.valueOf(status));

        assertEquals(PRIMARY, client.fetch(CVE));
        assertEquals(Arrays.asList(CVE, GHSA), requests);
    }

    @Test
    void doesNotUseAnAliasRecordForAnotherCve() throws Exception {
        payloads.put(GHSA, MAVEN.replace(CVE, "CVE-2020-0001"));

        assertFalse(client.resolveMavenCoordinate(CVE).isPresent());
    }

    @Test
    void doesNotFetchNonGhsaAliases() {
        String payload = "{\"id\":\"" + CVE + "\",\"aliases\":[\"CVE-2020-0001\",\"unrelated\"]}";
        payloads.put(CVE, payload);

        assertEquals(payload, client.fetch(CVE));
        assertEquals(Arrays.asList(CVE), requests);
    }

    @Test
    void aliasLookupsAreBoundedAndDeduplicated() {
        String payload = "{\"id\":\"" + CVE + "\",\"aliases\":[\"GHSA-aaaa-aaaa-aaaa\","
                + "\"GHSA-aaaa-aaaa-aaaa\",\"GHSA-bbbb-bbbb-bbbb\","
                + "\"GHSA-cccc-cccc-cccc\",\"GHSA-dddd-dddd-dddd\"]}";
        payloads.put(CVE, payload);

        assertEquals(payload, client.fetch(CVE));
        assertEquals(Arrays.asList(CVE, "GHSA-aaaa-aaaa-aaaa", "GHSA-bbbb-bbbb-bbbb",
                "GHSA-cccc-cccc-cccc"), requests);
    }

    @Test
    void originalHttpFailureIsPreservedForSourceStatusReporting() {
        statuses.put(CVE, HttpStatus.NOT_FOUND);

        assertThrows(WebClientResponseException.NotFound.class, () -> client.fetch(CVE));
    }

    private Mono<ClientResponse> response(ClientRequest request) {
        String path = request.url().getPath();
        String id = path.substring(path.lastIndexOf('/') + 1);
        requests.add(id);
        return Mono.just(ClientResponse.create(statuses.getOrDefault(id,
                        payloads.containsKey(id) ? HttpStatus.OK : HttpStatus.NOT_FOUND))
                .body(payloads.getOrDefault(id, "{}")).build());
    }
}
