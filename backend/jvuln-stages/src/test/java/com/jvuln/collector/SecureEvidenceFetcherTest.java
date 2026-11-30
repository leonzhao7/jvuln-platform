package com.jvuln.collector;

import com.jvuln.store.model.EvidenceResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecureEvidenceFetcherTest {

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/page");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/private-redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.2/private");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/page", exchange -> respond(exchange, 200,
                "text/html", "<html><body><nav>menu</nav><main>Trusted evidence text</main>"
                        + "<script>ignore me</script></body></html>"));
        server.createContext("/large", exchange -> respond(exchange, 200,
                "text/plain", repeat('x', 300)));
        server.createContext("/full", exchange -> respond(exchange, 200, "text/html",
                "<html><body><p>" + repeat('x', 512 * 1024 + 128)
                        + "</p><pre><code>if (a &lt; b) {\n\tverify();\n}</code></pre>"
                        + "<p>FINAL_EVIDENCE</p></body></html>"));
        server.createContext("/encoded", exchange -> respondBytes(exchange, 200,
                "text/html; charset=GBK", "<html><body>完整中文证据</body></html>"
                        .getBytes(Charset.forName("GBK"))));
        server.createContext("/xml", exchange -> respond(exchange, 200,
                "application/xml", "<payload>\n  <value>evidence</value>\n</payload>"));
        server.createContext("/huge", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, 8 * 1024 * 1024 + 1);
            exchange.getResponseBody().write(0);
            exchange.getResponseBody().flush();
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(200);
                respond(exchange, 200, "text/plain", "late");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void followsBoundedRedirectAndRemovesNonContentHtml() throws Exception {
        SecureEvidenceFetcher fetcher = fetcher(1024, 100, 3, 500, 500,
                allowingLoopbackPolicy());

        EvidencePageFetcher.FetchOutcome result = fetcher.fetch(baseUrl + "/redirect");

        assertEquals(EvidenceResult.FetchStatus.SUCCESS, result.getStatus());
        assertTrue(result.getExcerpt().contains("Trusted evidence text"));
        assertFalse(result.getExcerpt().contains("menu"));
        assertFalse(result.getExcerpt().contains("ignore me"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsRedirectTargetAfterRevalidatingIt(boolean fullPage) throws Exception {
        PublicUrlPolicy policy = new PublicUrlPolicy(
                host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")}) {
            @Override
            public URI requirePublic(String value) {
                if (value.contains("127.0.0.2")) {
                    throw new SecurityException("redirect target is private");
                }
                return URI.create(value);
            }
        };
        SecureEvidenceFetcher fetcher = fetcher(1024, 100, 3, 500, 500, policy);

        EvidencePageFetcher.FetchOutcome result = fullPage
                ? fetcher.fetchFullPage(baseUrl + "/private-redirect")
                : fetcher.fetch(baseUrl + "/private-redirect");

        assertEquals(EvidenceResult.FetchStatus.REJECTED, result.getStatus());
        assertTrue(result.getErrorMessage().contains("private"));
    }

    @Test
    void recordsOversizedAndTimedOutResponses() throws Exception {
        SecureEvidenceFetcher smallFetcher = fetcher(64, 100, 3, 500, 500,
                allowingLoopbackPolicy());
        SecureEvidenceFetcher timeoutFetcher = fetcher(1024, 100, 3, 500, 30,
                allowingLoopbackPolicy());

        EvidencePageFetcher.FetchOutcome oversized = smallFetcher.fetch(baseUrl + "/large");
        EvidencePageFetcher.FetchOutcome timedOut = timeoutFetcher.fetch(baseUrl + "/slow");

        assertEquals(EvidenceResult.FetchStatus.FAILED, oversized.getStatus());
        assertTrue(oversized.getErrorMessage().contains("size"));
        assertEquals(EvidenceResult.FetchStatus.TIMED_OUT, timedOut.getStatus());
    }

    @Test
    void fullPagePreservesTheTailAndCodeFormattingBeyondExcerptLimits() throws Exception {
        SecureEvidenceFetcher fetcher = fetcher(1024, 50, 3, 500, 500,
                allowingLoopbackPolicy());

        EvidencePageFetcher.FetchOutcome result = fetcher.fetchFullPage(baseUrl + "/full");

        assertEquals(EvidenceResult.FetchStatus.SUCCESS, result.getStatus());
        assertTrue(result.getExcerpt().contains("if (a < b) {\n\tverify();\n}"));
        assertTrue(result.getExcerpt().endsWith("FINAL_EVIDENCE"));
        assertTrue(result.getExcerpt().length() > 512 * 1024);
        assertTrue(result.getSource().contains("if (a &lt; b)"));
        assertTrue(result.getSource().endsWith("</body></html>"));
    }

    @Test
    void decodesThePageCharsetAndPreservesPlainXmlPayloads() throws Exception {
        SecureEvidenceFetcher fetcher = fetcher(1024, 50, 3, 500, 500,
                allowingLoopbackPolicy());

        EvidencePageFetcher.FetchOutcome encoded = fetcher.fetchFullPage(baseUrl + "/encoded");
        EvidencePageFetcher.FetchOutcome xml = fetcher.fetchFullPage(baseUrl + "/xml");

        assertEquals(EvidenceResult.FetchStatus.SUCCESS, encoded.getStatus());
        assertEquals("完整中文证据", encoded.getExcerpt());
        assertTrue(encoded.getSource().contains("完整中文证据"));
        assertEquals(EvidenceResult.FetchStatus.SUCCESS, xml.getStatus());
        assertEquals("<payload>\n  <value>evidence</value>\n</payload>", xml.getExcerpt());
    }

    @Test
    void fullPageDownloadsStillEnforceSizeAndTimeoutLimits() throws Exception {
        SecureEvidenceFetcher fetcher = fetcher(1024, 50, 3, 500, 500,
                allowingLoopbackPolicy());
        SecureEvidenceFetcher timeoutFetcher = fetcher(1024, 50, 3, 500, 30,
                allowingLoopbackPolicy());

        EvidencePageFetcher.FetchOutcome oversized = fetcher.fetchFullPage(baseUrl + "/huge");
        EvidencePageFetcher.FetchOutcome timedOut = timeoutFetcher.fetchFullPage(baseUrl + "/slow");

        assertEquals(EvidenceResult.FetchStatus.FAILED, oversized.getStatus());
        assertTrue(oversized.getErrorMessage().contains("size"), oversized.getErrorMessage());
        assertEquals(EvidenceResult.FetchStatus.TIMED_OUT, timedOut.getStatus());
    }

    private SecureEvidenceFetcher fetcher(int bytes, int chars, int redirects,
                                          int connectTimeout, int readTimeout,
                                          PublicUrlPolicy policy) {
        return new SecureEvidenceFetcher(policy, bytes, chars, redirects,
                connectTimeout, readTimeout);
    }

    private PublicUrlPolicy allowingLoopbackPolicy() throws Exception {
        InetAddress publicAddress = InetAddress.getByName("93.184.216.34");
        return new PublicUrlPolicy(host -> new InetAddress[]{publicAddress});
    }

    private void respond(HttpExchange exchange, int status, String contentType,
                         String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        respondBytes(exchange, status, contentType, bytes);
    }

    private void respondBytes(HttpExchange exchange, int status, String contentType,
                              byte[] bytes) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }
}
