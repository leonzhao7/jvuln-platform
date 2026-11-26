package com.jvuln.collector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubProjectDownloaderTest {

    @TempDir
    Path tempDir;

    private final GitHubProjectDownloader downloader = new GitHubProjectDownloader(
            new ObjectMapper(), "", 1024 * 1024);

    @Test
    void recognizesRepositoryLinksAndRejectsGithubUtilityPages() {
        GitHubProjectDownloader.RepositoryInfo repository = downloader.repositoryInfo(
                "https://github.com/acme/cve-poc/issues/12");

        assertNotNull(repository);
        assertEquals("acme", repository.owner);
        assertEquals("cve-poc", repository.name);
        assertNull(downloader.repositoryInfo("https://github.com/advisories/GHSA-1234"));
        assertNull(downloader.repositoryInfo("https://example.org/acme/cve-poc"));
    }

    @Test
    void unpacksCompleteRepositoryFilesUnderTheReferenceDirectory() throws Exception {
        Path repository = tempDir.resolve("references/poc-repositories/acme__cve-poc");
        int files = downloader.unpackArchive(zip(
                "cve-poc-main/README.md", "setup instructions",
                "cve-poc-main/poc/exploit.sh", "echo proof"), repository);

        assertEquals(2, files);
        assertEquals("setup instructions", new String(Files.readAllBytes(repository.resolve("README.md")),
                StandardCharsets.UTF_8));
        assertEquals("echo proof", new String(Files.readAllBytes(repository.resolve("poc/exploit.sh")),
                StandardCharsets.UTF_8));
    }

    @Test
    void rejectsZipSlipEntries() throws Exception {
        Path repository = tempDir.resolve("references/poc-repositories/acme__bad");

        assertThrows(SecurityException.class, () -> downloader.unpackArchive(
                zip("repo-main/../../escape.txt", "outside"), repository));
        assertTrue(Files.notExists(tempDir.resolve("references/escape.txt")));
    }

    @Test
    void downloadsRepositoryThroughGithubApiRedirectWithSupportedAcceptHeader() throws Exception {
        byte[] archive = zip("acme-cve-123/README.md", "project reference",
                "acme-cve-123/docker-compose.yml", "services: {}");
        AtomicReference<String> archiveAccept = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/repos/acme/cve-poc", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/zipball/main")) {
                String accept = exchange.getRequestHeaders().getFirst("Accept");
                archiveAccept.set(accept);
                if (!"application/vnd.github+json".equals(accept)) {
                    exchange.sendResponseHeaders(415, -1);
                } else {
                    exchange.getResponseHeaders().set("Location", "/archive.zip");
                    exchange.sendResponseHeaders(302, -1);
                }
            } else {
                byte[] metadata = "{\"default_branch\":\"main\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, metadata.length);
                exchange.getResponseBody().write(metadata);
            }
            exchange.close();
        });
        server.createContext("/archive.zip", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.sendResponseHeaders(200, archive.length);
            exchange.getResponseBody().write(archive);
            exchange.close();
        });
        server.start();
        try {
            GitHubProjectDownloader client = new GitHubProjectDownloader(new ObjectMapper(), "",
                    1024 * 1024, "http://127.0.0.1:" + server.getAddress().getPort());

            GitHubProjectDownloader.DownloadResult result = client.download(
                    "https://github.com/acme/cve-poc", tempDir, "Public PoC");

            assertEquals("application/vnd.github+json", archiveAccept.get());
            assertEquals(2, result.fileCount);
            assertTrue(Files.exists(tempDir.resolve(result.repositoryPath).resolve("docker-compose.yml")));
            assertTrue(Files.exists(tempDir.resolve(result.manifestPath)));
            assertTrue(result.manifest.contains("README.md"));
        } finally {
            server.stop(0);
        }
    }

    private byte[] zip(String... pathAndContent) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < pathAndContent.length; i += 2) {
                zip.putNextEntry(new ZipEntry(pathAndContent[i]));
                zip.write(pathAndContent[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
