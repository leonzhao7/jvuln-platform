package com.jvuln.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.store.PocExpCredentialsService;
import com.jvuln.util.BoundedInput;
import com.jvuln.util.ReferenceFiles;
import com.jvuln.util.RequestLogContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Component
class MineruUrlExtractor {

    private static final int MAX_POLLS = 12;
    private static final long POLL_INTERVAL_MS = 5000L;
    private static final int MAX_ZIP_BYTES = 64 * 1024 * 1024;

    private final String fallbackToken;
    private final PocExpCredentialsService credentialsService;
    private final ObjectMapper mapper;
    private final WebClient client;
    private final PublicUrlPolicy urlPolicy;

    @Autowired
    MineruUrlExtractor(@Value("${jvuln.mineru.api-token:}") String token,
                       ObjectMapper mapper, PocExpCredentialsService credentialsService) {
        this.fallbackToken = token == null ? "" : token.trim();
        this.credentialsService = credentialsService;
        this.mapper = mapper;
        this.urlPolicy = new PublicUrlPolicy();
        this.client = WebClient.builder()
                .baseUrl("https://mineru.net")
                .clientConnector(new ReactorClientHttpConnector(
                        HttpClient.create().responseTimeout(Duration.ofSeconds(45))))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(MAX_ZIP_BYTES))
                .filter(RequestLogContext.webRequestFilter())
                .defaultHeader("User-Agent", "JVuln-Platform/1.0")
                .build();
    }

    MineruUrlExtractor(String token, ObjectMapper mapper) {
        this(token, mapper, null);
    }

    boolean isConfigured() {
        return !token().isEmpty();
    }

    ExtractionResult extract(String url, String title, Path cveRoot) throws Exception {
        urlPolicy.requirePublic(url);
        String apiToken = token();
        if (apiToken.isEmpty()) throw new IllegalStateException("MinerU API token is not configured");
        String taskId = submit(url, apiToken);
        JsonNode completed = poll(taskId, apiToken);
        String zipUrl = completed.path("full_zip_url").asText("");
        if (zipUrl.isEmpty()) throw new IOException("MinerU completed without a result archive");
        urlPolicy.requirePublic(zipUrl);
        byte[] zip = downloadZip(zipUrl);
        String markdown = extractFullMarkdown(zip);
        if (markdown.trim().isEmpty()) throw new IOException("MinerU result contains no full.md content");
        String contentPath = ReferenceFiles.writeMarkdown(cveRoot, url, title, markdown);
        return new ExtractionResult(markdown, contentPath);
    }

    private String submit(String url, String apiToken) throws Exception {
        ObjectNode body = mapper.createObjectNode();
        body.put("url", url);
        body.put("model_version", modelVersion(url));
        JsonNode response = client.post().uri("/api/v4/extract/task")
                .header("Authorization", "Bearer " + apiToken)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve().bodyToMono(JsonNode.class)
                .block(Duration.ofSeconds(50));
        if (response == null || response.path("code").asInt(-1) != 0) {
            throw new IOException("MinerU rejected URL extraction: "
                    + (response == null ? "empty response" : response.path("msg").asText("unknown error")));
        }
        String taskId = response.path("data").path("task_id").asText("");
        if (taskId.isEmpty()) throw new IOException("MinerU response did not include task_id");
        return taskId;
    }

    private JsonNode poll(String taskId, String apiToken) throws Exception {
        for (int attempt = 0; attempt < MAX_POLLS; attempt++) {
            Thread.sleep(POLL_INTERVAL_MS);
            JsonNode response = client.get().uri("/api/v4/extract/task/{taskId}", taskId)
                    .header("Authorization", "Bearer " + apiToken)
                    .retrieve().bodyToMono(JsonNode.class)
                    .block(Duration.ofSeconds(50));
            if (response == null || response.path("code").asInt(-1) != 0) {
                throw new IOException("MinerU task polling failed: "
                        + (response == null ? "empty response" : response.path("msg").asText("unknown error")));
            }
            JsonNode data = response.path("data");
            String state = data.path("state").asText("");
            if ("done".equalsIgnoreCase(state)) return data;
            if ("failed".equalsIgnoreCase(state)) {
                throw new IOException("MinerU extraction failed: " + data.path("err_msg").asText("unknown error"));
            }
        }
        throw new IOException("MinerU extraction task timed out while processing");
    }

    private byte[] downloadZip(String url) throws Exception {
        try {
            byte[] zip = client.get().uri(url).retrieve().bodyToMono(byte[].class)
                    .block(Duration.ofSeconds(90));
            if (zip == null || zip.length == 0) throw new IOException("MinerU result archive is empty");
            if (zip.length > MAX_ZIP_BYTES) throw new IOException("MinerU result archive is too large");
            return zip;
        } catch (DataBufferLimitException e) {
            throw new IOException("MinerU result archive exceeded the configured size limit", e);
        }
    }

    String extractFullMarkdown(byte[] archive) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (!entry.isDirectory() && ("full.md".equals(name)
                        || name.endsWith("/full.md"))) {
                    return new String(BoundedInput.read(zip, 8 * 1024 * 1024, entry.getSize()),
                            StandardCharsets.UTF_8);
                }
                zip.closeEntry();
            }
        }
        throw new IOException("MinerU result archive does not contain full.md");
    }

    private String modelVersion(String url) {
        String path;
        try {
            path = java.net.URI.create(url).getPath();
        } catch (IllegalArgumentException e) {
            path = "";
        }
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf") || lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".webp")) {
            return "vlm";
        }
        return "MinerU-HTML";
    }

    private String token() {
        return credentialsService == null ? fallbackToken : credentialsService.getMineruApiToken();
    }

    static final class ExtractionResult {
        final String markdown;
        final String contentPath;

        ExtractionResult(String markdown, String contentPath) {
            this.markdown = markdown;
            this.contentPath = contentPath;
        }
    }
}
