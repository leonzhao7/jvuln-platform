package com.jvuln.collector;

import com.jvuln.store.model.PocExpFinding;
import com.jvuln.store.model.PocExpSearchResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PocExpCollectorFallbackTest {

    private static final String REJECTION = "MinerU rejected URL extraction: unsupported webpage";
    private static final String PAGE = "<html><body><h1>PoC reproduction</h1><p>"
            + String.join("", Collections.nCopies(24000, "x"))
            + "</p><pre><code>String token = \"末尾证据\";\n\tSystem.out.println(token);"
            + "</code></pre></body></html>";

    @TempDir
    Path tempDir;
    private HttpServer server;
    private ExecutorService executor;
    private String baseUrl;
    private MineruUrlExtractor mineru;
    private List<String> progress;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/page", exchange -> respond(exchange, "text/html", PAGE));
        server.createContext("/binary", exchange -> respond(exchange, "application/pdf", "%PDF-1.7"));
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(200);
                respond(exchange, "text/plain", "late response");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                exchange.close();
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        mineru = mock(MineruUrlExtractor.class);
        when(mineru.isConfigured()).thenReturn(true);
        doThrow(new IOException(REJECTION)).when(mineru).extract(anyString(), anyString(), any(Path.class));
        progress = new ArrayList<>();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void downloadsCompletePageWhenMineruRejectsItAndBoundsOnlyThePreview() throws Exception {
        PocExpFinding finding = collect(fetcher(500), "/page").getFindings().get(0);
        String path = finding.getContentPath();
        String saved = new String(Files.readAllBytes(tempDir.resolve(path)), StandardCharsets.UTF_8);
        String sourcePath = path.substring(0, path.length() - 3) + ".source.html";

        assertEquals("FETCHED", finding.getStatus());
        assertEquals("", finding.getErrorMessage());
        assertTrue(saved.contains("String token = \"末尾证据\";\n\tSystem.out.println(token);"));
        assertTrue(saved.contains(sourcePath));
        assertEquals(PAGE, new String(Files.readAllBytes(tempDir.resolve(sourcePath)),
                StandardCharsets.UTF_8));
        assertTrue(finding.getExtractedContent().contains("truncated; read the referenced local file"));
        assertTrue(finding.getExtractedContent().length() < 12100);
        assertFalse(finding.getExtractedContent().contains("末尾证据"));
        assertTrue(progress.stream().anyMatch(message -> message.contains("Downloaded full PoC/EXP page")));
    }

    @Test
    void downloadsFullPageWhenMineruIsNotConfigured() throws Exception {
        when(mineru.isConfigured()).thenReturn(false);

        PocExpFinding finding = collect(fetcher(500), "/page").getFindings().get(0);

        assertEquals("FETCHED", finding.getStatus());
        assertTrue(Files.isRegularFile(tempDir.resolve(finding.getContentPath())));
        verify(mineru, never()).extract(anyString(), anyString(), any(Path.class));
    }

    @Test
    void retainsBothFailureReasonsWhenThePageCannotBeDownloaded() {
        PocExpSearchResult result = collect(fetcher(500), "/missing");
        PocExpFinding finding = result.getFindings().get(0);

        assertEquals("COMPLETED", result.getSearchStatus().getStatus());
        assertEquals("FAILED", finding.getStatus());
        assertTrue(finding.getErrorMessage().contains(REJECTION));
        assertTrue(finding.getErrorMessage().contains("HTTP 404"));
        assertEquals("", finding.getContentPath());
        assertFalse(Files.exists(tempDir.resolve("references")));
    }

    @Test
    void recordsAFullPageDownloadTimeout() {
        PocExpFinding finding = collect(fetcher(30), "/slow").getFindings().get(0);

        assertEquals("FAILED", finding.getStatus());
        assertTrue(finding.getErrorMessage().contains(REJECTION));
        assertTrue(finding.getErrorMessage().contains("timed out"));
    }

    @Test
    void doesNotSaveBinaryResponsesAsPageText() {
        PocExpFinding finding = collect(fetcher(500), "/binary").getFindings().get(0);

        assertEquals("FAILED", finding.getStatus());
        assertTrue(finding.getErrorMessage().contains("not HTML or text"));
        assertEquals("", finding.getContentPath());
    }

    @Test
    void cancellationDoesNotStartAFallbackDownload() throws Exception {
        doThrow(new InterruptedException("cancelled")).when(mineru)
                .extract(anyString(), anyString(), any(Path.class));
        EvidencePageFetcher fallback = mock(EvidencePageFetcher.class);

        try {
            assertThrows(IllegalStateException.class, () -> collect(fallback, "/page"));
            assertTrue(Thread.currentThread().isInterrupted());
            verifyNoInteractions(fallback);
            assertFalse(Files.exists(tempDir.resolve("references")));
        } finally {
            Thread.interrupted();
        }
    }

    private PocExpSearchResult collect(EvidencePageFetcher fetcher, String path) {
        PocExpFinding finding = new PocExpFinding("PoC page", baseUrl + path, "TAVILY_POC",
                "search excerpt", "search excerpt", "DISCOVERED", "", "", "", "");
        TavilyPocSearcher searcher = mock(TavilyPocSearcher.class);
        when(searcher.isConfigured()).thenReturn(true);
        when(searcher.search(anyString(), any()))
                .thenReturn(PocExpSearchResult.completed(Collections.singletonList(finding), 1));
        return new PocExpCollector(searcher, mock(GitHubProjectDownloader.class), mineru, fetcher)
                .collect("CVE-2021-21350", tempDir, progress::add);
    }

    private SecureEvidenceFetcher fetcher(int readTimeout) {
        PublicUrlPolicy policy = new PublicUrlPolicy(
                host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")});
        return new SecureEvidenceFetcher(policy, 1024, 50, 3, 500, readTimeout);
    }

    private void respond(HttpExchange exchange, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
