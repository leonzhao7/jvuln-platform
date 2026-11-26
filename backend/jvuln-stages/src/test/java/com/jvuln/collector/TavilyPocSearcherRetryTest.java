package com.jvuln.collector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.model.PocExpSearchResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.server.HttpServer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TavilyPocSearcherRetryTest {
    private final AtomicInteger requests = new AtomicInteger();
    private final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();
    private final AtomicReference<String> body = new AtomicReference<>(
            "{\"results\":[{\"title\":\"PoC\",\"url\":\"https://example.org/poc\"}]}");
    private volatile boolean stall;
    private DisposableServer server;

    @BeforeEach
    void startServer() {
        server = HttpServer.create().host("127.0.0.1").port(0)
                .handle((request, response) -> {
                    requests.incrementAndGet();
                    if (stall) return Mono.<Void>never();
                    Integer status = statuses.poll();
                    return response.status(status == null ? 200 : status)
                            .header("Content-Type", "application/json")
                            .sendString(Mono.just(body.get()));
                }).bindNow();
    }

    @AfterEach
    void stopServer() {
        server.disposeNow();
    }

    @Test
    void retriesReadTimeoutsThreeTimesAndReturnsTheFinalFailure() {
        stall = true;
        List<String> progress = new ArrayList<>();

        PocExpSearchResult result = searcher(Duration.ofMillis(150))
                .search("CVE-2021-21350", progress::add);

        assertEquals(4, requests.get());
        assertEquals("FAILED", result.getSearchStatus().getStatus());
        assertEquals(4, result.getSearchStatus().getAttempts());
        assertTrue(result.getSearchStatus().getErrorMessage().contains("ReadTimeoutException"));
        assertTrue(result.getFindings().isEmpty());
        assertTrue(progress.contains("Tavily PoC/EXP search retry 3/3"));
    }

    @Test
    void recoversAfterTransientServiceFailures() {
        statuses.add(503);
        statuses.add(503);

        PocExpSearchResult result = searcher(Duration.ofSeconds(2))
                .search("CVE-2021-21350", ignored -> {});

        assertEquals(3, requests.get());
        assertEquals("COMPLETED", result.getSearchStatus().getStatus());
        assertEquals(3, result.getSearchStatus().getAttempts());
        assertEquals("https://example.org/poc", result.getFindings().get(0).getUrl());
    }

    @Test
    void doesNotRetryInvalidCredentials() {
        statuses.add(401);

        PocExpSearchResult result = searcher(Duration.ofSeconds(2))
                .search("CVE-2021-21350", ignored -> {});

        assertEquals(1, requests.get());
        assertEquals("FAILED", result.getSearchStatus().getStatus());
        assertEquals(1, result.getSearchStatus().getAttempts());
        assertTrue(result.getSearchStatus().getErrorMessage().contains("401"));
    }

    @Test
    void keepsSuccessfulEmptySearchesSeparateFromFailures() {
        body.set("{\"results\":[]}");

        PocExpSearchResult result = searcher(Duration.ofSeconds(2))
                .search("CVE-2021-21350", ignored -> {});

        assertEquals(1, requests.get());
        assertEquals("COMPLETED", result.getSearchStatus().getStatus());
        assertTrue(result.getSearchStatus().getErrorMessage().isEmpty());
        assertTrue(result.getFindings().isEmpty());
    }

    private TavilyPocSearcher searcher(Duration timeout) {
        WebClient client = WebClient.builder()
                .baseUrl("http://127.0.0.1:" + server.port())
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create().responseTimeout(timeout)))
                .build();
        return new TavilyPocSearcher("test-key", new ObjectMapper(), null, client);
    }
}
