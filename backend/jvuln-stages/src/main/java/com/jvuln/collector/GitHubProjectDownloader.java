package com.jvuln.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.util.ContentHash;
import com.jvuln.util.RequestLogContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriUtils;
import reactor.netty.http.client.HttpClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static com.jvuln.util.ValueUtils.limit;

@Component
class GitHubProjectDownloader {

    private static final Pattern REPOSITORY_URL = Pattern.compile(
            "^/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)(?:/.*)?$");
    private static final List<String> NON_REPOSITORY_PATHS = java.util.Arrays.asList(
            "issues", "pull", "commit", "commits", "discussions", "actions",
            "releases", "wiki", "projects", "security", "settings", "search",
            "topics", "sponsors", "orgs", "login", "advisories");
    private static final long MAX_EXPANDED_BYTES = 512L * 1024 * 1024;
    private static final int MAX_FILES = 20000;
    private static final int MAX_MANIFEST_FILES = 2000;

    private final ObjectMapper mapper;
    private final WebClient apiClient;
    private final WebClient archiveClient;
    private final int maxArchiveBytes;

    @Autowired
    GitHubProjectDownloader(ObjectMapper mapper,
                            @Value("${jvuln.github.token:}") String token,
                            @Value("${jvuln.poc-exp.github-max-archive-bytes:134217728}") int maxArchiveBytes) {
        this(mapper, token, maxArchiveBytes, "https://api.github.com");
    }

    GitHubProjectDownloader(ObjectMapper mapper, String token, int maxArchiveBytes, String apiBaseUrl) {
        this.mapper = mapper;
        this.maxArchiveBytes = Math.max(1, maxArchiveBytes);
        HttpClient apiHttp = HttpClient.create().responseTimeout(Duration.ofSeconds(40));
        WebClient.Builder apiBuilder = WebClient.builder()
                .baseUrl(apiBaseUrl)
                .clientConnector(new ReactorClientHttpConnector(apiHttp))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(2 * 1024 * 1024))
                .filter(RequestLogContext.webRequestFilter())
                .defaultHeader("User-Agent", "JVuln-Platform/1.0")
                .defaultHeader("Accept", "application/vnd.github+json");
        if (token != null && !token.trim().isEmpty()) {
            apiBuilder.defaultHeader("Authorization", "Bearer " + token.trim());
        }
        this.apiClient = apiBuilder.build();
        this.archiveClient = WebClient.builder()
                .baseUrl(apiBaseUrl)
                .clientConnector(new ReactorClientHttpConnector(
                        HttpClient.create().followRedirect(true).responseTimeout(Duration.ofSeconds(90))))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(this.maxArchiveBytes))
                .filter(RequestLogContext.webRequestFilter())
                .defaultHeader("User-Agent", "JVuln-Platform/1.0")
                .build();
    }

    RepositoryInfo repositoryInfo(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            if (!"github.com".equalsIgnoreCase(uri.getHost())) return null;
            Matcher matcher = REPOSITORY_URL.matcher(uri.getPath() == null ? "" : uri.getPath());
            if (!matcher.matches()) return null;
            String owner = matcher.group(1);
            String repo = trimGitSuffix(matcher.group(2));
            if (owner.isEmpty() || repo.isEmpty() || NON_REPOSITORY_PATHS.contains(
                    owner.toLowerCase(Locale.ROOT))) return null;
            return new RepositoryInfo(owner, repo);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    DownloadResult download(String url, Path cveRoot, String title) throws Exception {
        RepositoryInfo repository = repositoryInfo(url);
        if (repository == null) throw new IllegalArgumentException("URL is not a GitHub project URL");
        JsonNode metadata = apiClient.get()
                .uri("/repos/{owner}/{repo}", repository.owner, repository.name)
                .retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(45));
        String branch = metadata == null ? "" : metadata.path("default_branch").asText("");
        if (branch.trim().isEmpty()) throw new IOException("GitHub repository has no default branch");

        String encodedBranch = UriUtils.encodePathSegment(branch, StandardCharsets.UTF_8);
        byte[] archive;
        try {
            archive = archiveClient.get()
                    .uri("/repos/" + repository.owner + "/" + repository.name
                            + "/zipball/" + encodedBranch)
                    .accept(MediaType.parseMediaType("application/vnd.github+json"))
                    .retrieve().bodyToMono(byte[].class).block(Duration.ofSeconds(100));
        } catch (DataBufferLimitException e) {
            throw new IOException("GitHub project archive exceeded the configured download limit", e);
        }
        if (archive == null || archive.length == 0) {
            throw new IOException("GitHub returned an empty project archive");
        }

        Path repositoryRoot = cveRoot.resolve("references/poc-repositories")
                .resolve(repository.owner + "__" + repository.name + "-"
                        + ContentHash.sha256(url).substring(0, 10)).normalize();
        if (!repositoryRoot.startsWith(cveRoot)) throw new SecurityException("Invalid repository path");
        int fileCount = unpackArchive(archive, repositoryRoot);
        if (fileCount == 0) throw new IOException("GitHub archive contained no project files");

        String manifest = writeManifest(repositoryRoot, title, url, fileCount);
        String relative = cveRoot.relativize(repositoryRoot).toString().replace('\\', '/');
        return new DownloadResult(relative, relative + "/PROJECT-MANIFEST.txt", fileCount, manifest);
    }

    int unpackArchive(byte[] archive, Path repositoryRoot) throws IOException {
        Files.createDirectories(repositoryRoot);
        long[] expandedBytes = {0L};
        int[] fileCount = {0};
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                extractEntry(zip, entry, repositoryRoot, expandedBytes, fileCount);
                zip.closeEntry();
            }
        }
        return fileCount[0];
    }

    private void extractEntry(InputStream zip, ZipEntry entry, Path root,
                              long[] expandedBytes, int[] fileCount) throws IOException {
        String name = entry.getName().replace('\\', '/');
        int firstSlash = name.indexOf('/');
        if (firstSlash < 0 || firstSlash == name.length() - 1) return;
        String relative = name.substring(firstSlash + 1);
        Path target = root.resolve(relative).normalize();
        if (!target.startsWith(root) || relative.startsWith("/")) {
            throw new SecurityException("GitHub archive contained an unsafe path");
        }
        if (entry.isDirectory()) {
            Files.createDirectories(target);
            return;
        }
        if (++fileCount[0] > MAX_FILES) throw new IOException("GitHub project has too many files");
        Files.createDirectories(target.getParent());
        try (java.io.OutputStream output = Files.newOutputStream(target)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = zip.read(buffer)) != -1) {
                expandedBytes[0] += count;
                if (expandedBytes[0] > MAX_EXPANDED_BYTES) {
                    throw new IOException("GitHub project exceeded the expanded download limit");
                }
                output.write(buffer, 0, count);
            }
        }
    }

    private String writeManifest(Path repositoryRoot, String title, String url,
                                 int totalFiles) throws IOException {
        List<Path> files = new ArrayList<>();
        try (java.util.stream.Stream<Path> walk = Files.walk(repositoryRoot)) {
            walk.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().equals("PROJECT-MANIFEST.txt"))
                    .forEach(files::add);
        }
        Collections.sort(files);
        StringBuilder out = new StringBuilder();
        out.append("PoC/EXP reference project\nTitle: ").append(limit(title, 300))
                .append("\nSource: ").append(url)
                .append("\nFiles extracted: ").append(totalFiles).append("\n\n");
        int shown = Math.min(files.size(), MAX_MANIFEST_FILES);
        for (int i = 0; i < shown; i++) {
            Path file = files.get(i);
            out.append(repositoryRoot.relativize(file).toString().replace('\\', '/'))
                    .append(" (").append(Files.size(file)).append(" bytes)\n");
        }
        if (shown < files.size()) {
            out.append("... manifest truncated; ").append(files.size() - shown)
                    .append(" additional files exist in this repository snapshot.\n");
        }
        Files.write(repositoryRoot.resolve("PROJECT-MANIFEST.txt"),
                out.toString().getBytes(StandardCharsets.UTF_8));
        return out.toString();
    }

    private String trimGitSuffix(String repo) {
        return repo.endsWith(".git") ? repo.substring(0, repo.length() - 4) : repo;
    }

    static final class RepositoryInfo {
        final String owner;
        final String name;

        RepositoryInfo(String owner, String name) {
            this.owner = owner;
            this.name = name;
        }
    }

    static final class DownloadResult {
        final String repositoryPath;
        final String manifestPath;
        final int fileCount;
        final String manifest;

        DownloadResult(String repositoryPath, String manifestPath,
                       int fileCount, String manifest) {
            this.repositoryPath = repositoryPath;
            this.manifestPath = manifestPath;
            this.fileCount = fileCount;
            this.manifest = manifest;
        }
    }
}
