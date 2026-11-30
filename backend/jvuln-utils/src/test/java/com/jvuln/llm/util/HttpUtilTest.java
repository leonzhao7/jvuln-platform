package com.jvuln.llm.util;

import com.jvuln.store.ProxySettingsRepository;
import com.jvuln.store.ProxySettingsService;
import com.jvuln.store.entity.ProxySettings;
import com.jvuln.util.DbProxyConfigProvider;
import com.jvuln.util.DbProxyConfigProvider.Scope;
import com.jvuln.util.RequestLogContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;
import reactor.netty.tcp.TcpServer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HttpUtilTest {

    private final ProxySettings settings = new ProxySettings();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger status = new AtomicInteger(200);
    private DisposableServer server;
    private HttpUtil http;
    private DbProxyConfigProvider provider;

    @BeforeEach
    void startServer() {
        ProxySettingsRepository repository = mock(ProxySettingsRepository.class);
        when(repository.findAll()).thenReturn(Collections.singletonList(settings));
        provider = new DbProxyConfigProvider(new ProxySettingsService(repository));
        http = new HttpUtil(provider);
        server = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes
                .get("/status", (request, response) -> {
                    requests.incrementAndGet();
                    return response.status(status.get()).sendString(Mono.just("ok"));
                })
                .get("/slow", (request, response) -> {
                    requests.incrementAndGet();
                    return response.sendString(Mono.delay(Duration.ofMillis(300)).thenReturn("ok"));
                })
                .get("/stream", (request, response) -> {
                    requests.incrementAndGet();
                    return response.header("Content-Type", "text/event-stream").sendString(
                            Mono.just("data: first\n\n").concatWith(Mono.<String>never()));
                })
                .post("/write", (request, response) -> {
                    requests.incrementAndGet();
                    return response.status(503).send();
                }))
                .bindNow();
    }

    @AfterEach
    void stopServer() {
        server.disposeNow();
    }

    @Test
    void sameClientUsesTheLatestRetryBudgetAndRecordsEveryAttempt() {
        HttpUtil.Client client = client();
        status.set(503);
        settings.setHttpMaxRetries(0);
        assertThrows(WebClientResponseException.ServiceUnavailable.class,
                () -> client.execute(web -> web.get().uri("/status").retrieve().bodyToMono(String.class)));
        assertEquals(1, requests.get());

        settings.setHttpMaxRetries(1);
        List<String> notices = new ArrayList<>();
        try (RequestLogContext.Scope ignored = RequestLogContext.bind(notices::add)) {
            assertThrows(WebClientResponseException.ServiceUnavailable.class,
                    () -> client.execute(web -> web.get().uri("/status").retrieve().bodyToMono(String.class)));
        }
        assertEquals(3, requests.get());
        assertEquals(2, notices.size());
    }

    @Test
    void doesNotReplayAnUnsafeWriteOrRetryInvalidCredentials() {
        settings.setHttpMaxRetries(2);
        status.set(401);
        HttpUtil.Client client = client();
        assertThrows(WebClientResponseException.Unauthorized.class,
                () -> client.execute(web -> web.get().uri("/status").retrieve().bodyToMono(String.class)));
        assertThrows(WebClientResponseException.ServiceUnavailable.class,
                () -> client.executeOnce(web -> web.post().uri("/write").retrieve().bodyToMono(String.class)));
        assertEquals(2, requests.get());
    }

    @Test
    void routesRetryBudgetsIndependentlyAndHonorsZero() {
        settings.setHttpMaxRetries(1);
        settings.setLlmMaxRetries(0);
        status.set(503);

        assertThrows(WebClientResponseException.ServiceUnavailable.class, () -> requestStatus(client()));
        assertEquals(2, requests.get());

        HttpUtil.Client llm = http.llmClient(builder -> builder.baseUrl(baseUrl()));
        assertThrows(WebClientResponseException.ServiceUnavailable.class, () -> requestStatus(llm));
        assertEquals(3, requests.get());
    }

    @Test
    void appliesDifferentReadTimeoutsToUrlAndLlmRequests() {
        settings.setUrlConnectTimeout(5000);
        settings.setUrlReadTimeout(100);
        assertEquals(5000, provider.getProxyConfig(Scope.LLM).getConnectTimeout());
        settings.setLlmConnectTimeout(9000);
        settings.setLlmTimeout(2000);
        assertEquals(5000, provider.getProxyConfig(Scope.URL).getConnectTimeout());
        assertEquals(9000, provider.getProxyConfig(Scope.LLM).getConnectTimeout());
        settings.setHttpMaxRetries(1);
        RuntimeException error = assertThrows(RuntimeException.class,
                () -> client().execute(web -> web.get().uri("/slow").retrieve().bodyToMono(String.class)));
        assertTrue(HttpUtil.isTimeout(error), error.toString());
        assertEquals(2, requests.get());

        HttpUtil.Client llm = http.llmClient(builder -> builder.baseUrl(baseUrl()));
        assertEquals("ok", llm.execute(web -> web.get().uri("/slow").retrieve().bodyToMono(String.class)));
        assertEquals(3, requests.get());
    }

    @Test
    void selectsTheConfiguredProxyPerProfileAndCanOverrideTheSharedProxy() {
        AtomicInteger sharedAttempts = new AtomicInteger();
        AtomicInteger llmAttempts = new AtomicInteger();
        DisposableServer shared = rejectingProxy(sharedAttempts);
        DisposableServer dedicated = null;
        try {
            dedicated = rejectingProxy(llmAttempts);
            settings.setHttpMaxRetries(0);
            settings.setProxyType("HTTP");
            settings.setProxyHost("127.0.0.1");
            settings.setProxyPort(shared.port());
            settings.setProxyScope("url");
            HttpUtil.Client url = client();
            HttpUtil.Client llm = http.llmClient(builder -> builder.baseUrl(baseUrl()));

            assertThrows(WebClientRequestException.class, () -> requestStatus(url));
            assertEquals("ok", requestStatus(llm));
            assertEquals(1, sharedAttempts.get());

            settings.setProxyScope("llm");
            assertEquals("ok", requestStatus(url));
            assertThrows(WebClientRequestException.class, () -> requestStatus(llm));
            assertEquals(2, sharedAttempts.get());

            settings.setProxyScope("all");
            settings.setLlmProxyType("HTTP");
            settings.setLlmProxyHost("127.0.0.1");
            settings.setLlmProxyPort(dedicated.port());
            assertThrows(WebClientRequestException.class, () -> requestStatus(url));
            assertThrows(WebClientRequestException.class, () -> llm.stream(web -> web.get().uri("/stream")
                    .retrieve().bodyToFlux(String.class)).blockLast(Duration.ofSeconds(5)));
            assertEquals(3, sharedAttempts.get());
            assertEquals(1, llmAttempts.get());

            settings.setLlmProxyType("NONE");
            assertEquals("ok", requestStatus(llm));
            assertEquals(3, requests.get());
        } finally {
            if (dedicated != null) dedicated.disposeNow();
            shared.disposeNow();
        }
    }

    @Test
    void doesNotReplayAStreamAfterItHasDeliveredData() {
        settings.setLlmTimeout(500);
        settings.setHttpMaxRetries(1);
        HttpUtil.Client llm = http.llmClient(builder -> builder.baseUrl(baseUrl()));
        AtomicReference<String> delivered = new AtomicReference<>();
        RuntimeException error = assertThrows(RuntimeException.class, () -> llm.stream(web -> web.get()
                        .uri("/stream").retrieve().bodyToFlux(String.class))
                .doOnNext(delivered::set).blockLast(Duration.ofSeconds(5)));

        assertEquals("first", delivered.get());
        assertTrue(HttpUtil.isTimeout(error), error.toString());
        assertEquals(1, requests.get());
    }

    private HttpUtil.Client client() {
        return http.client(builder -> builder.baseUrl(baseUrl()).filter(RequestLogContext.webRequestFilter()));
    }

    private String requestStatus(HttpUtil.Client client) {
        return client.execute(web -> web.get().uri("/status").retrieve().bodyToMono(String.class));
    }

    private DisposableServer rejectingProxy(AtomicInteger attempts) {
        return TcpServer.create().host("127.0.0.1").port(0).handle((in, out) -> in.receive().asString().next()
                .filter(message -> message.startsWith("CONNECT "))
                .flatMap(message -> {
                    attempts.incrementAndGet();
                    return out.sendString(Mono.just("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n")).then();
                })).bindNow();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.port();
    }
}
