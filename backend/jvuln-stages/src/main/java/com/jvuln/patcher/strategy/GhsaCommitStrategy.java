package com.jvuln.patcher.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.patcher.DiffParser;
import com.jvuln.util.RequestLogContext;
import com.jvuln.util.ValueUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Independent of Stage 1 results: queries GHSA directly for the CVE,
 * and fetches diffs for referenced commits or merged upstream pull requests.
 */
@Component
public class GhsaCommitStrategy implements LocateStrategy {

    private static final Logger log = LoggerFactory.getLogger(GhsaCommitStrategy.class);
    private static final String GITHUB_REPO = "https?://github\\.com/([a-z0-9-]+/[a-z0-9_.-]+?)";
    private static final String URL_SUFFIX = "/?(?:[?#].*)?";
    private static final Pattern REPO_URL = Pattern.compile(
            GITHUB_REPO + "(?:\\.git)?" + URL_SUFFIX, Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMIT_URL = Pattern.compile(
            GITHUB_REPO + "/commit/([a-f0-9]{7,40})(?:\\.diff|\\.patch)?" + URL_SUFFIX,
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PULL_URL = Pattern.compile(
            GITHUB_REPO + "/pull/([1-9][0-9]*)" + URL_SUFFIX, Pattern.CASE_INSENSITIVE);
    private static final Pattern FULL_SHA = Pattern.compile("[a-fA-F0-9]{40}");
    private static final String JSON = "application/vnd.github+json";
    private static final String DIFF = "application/vnd.github.diff";

    private final HttpUtil.Client webClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public GhsaCommitStrategy(@Value("${jvuln.github.token:}") String token, HttpUtil http) {
        this.webClient = http.client(builder -> {
            builder
                    .baseUrl("https://api.github.com")
                    .codecs(c -> c.defaultCodecs().maxInMemorySize(5 * 1024 * 1024))
                    .filter(RequestLogContext.webRequestFilter())
                    .defaultHeader("User-Agent", "JVuln-Platform/1.0");
            if (token != null && !token.trim().isEmpty()) {
                builder.defaultHeader("Authorization", "Bearer " + token);
            }
        });
    }

    @Override
    public String name() { return "ghsa-commit"; }

    @Override
    public int priority() { return 2; }

    @Override
    public Optional<PatchResult> locate(String cveId, String sourceRepo, List<String> knownCommits)
            throws Exception {
        log.info("GhsaCommitStrategy: querying GHSA for {}", cveId);

        String raw = fetch("/advisories?cve_id=" + cveId, JSON);
        if (raw == null) return Optional.empty();
        JsonNode advisories = mapper.readTree(raw);
        if (!advisories.isArray() || advisories.isEmpty()) return Optional.empty();

        JsonNode advisory = advisories.path(0);
        JsonNode references = advisory.path("references");
        for (JsonNode ref : references) {
            String url = ref.asText("");
            Matcher commit = COMMIT_URL.matcher(url);
            if (!commit.matches()) continue;

            String hash = commit.group(2);
            try {
                String diff = fetch("/repos/" + commit.group(1) + "/commits/" + hash, DIFF);
                if (diff != null && diff.contains("diff --git")) {
                    log.info("GhsaCommitStrategy: got diff for {}, size={}c", hash, diff.length());
                    return Optional.of(new PatchResult(url, hash, "", diff));
                }
            } catch (Exception e) {
                log.warn("GhsaCommitStrategy: failed to fetch commit {}: {}", hash, e.getMessage());
            }
        }

        if (advisory.hasNonNull("withdrawn_at")) return Optional.empty();
        String sourceLocation = advisory.path("source_code_location").asText("").trim();
        Matcher upstream = REPO_URL.matcher(sourceLocation.isEmpty() ? ValueUtils.text(sourceRepo).trim() : sourceLocation);
        if (!upstream.matches()) return Optional.empty();
        String upstreamRepo = upstream.group(1);

        for (JsonNode ref : references) {
            String url = ref.asText("");
            Matcher pull = PULL_URL.matcher(url);
            if (!pull.matches() || !upstreamRepo.equalsIgnoreCase(pull.group(1))) continue;

            Optional<PatchResult> result = locatePullRequest(url, upstreamRepo, pull.group(2));
            if (result.isPresent()) return result;
        }
        return Optional.empty();
    }

    private Optional<PatchResult> locatePullRequest(String url, String upstreamRepo, String number) {
        String path = "/repos/" + upstreamRepo + "/pulls/" + number;
        try {
            String raw = fetch(path, JSON);
            if (raw == null) return Optional.empty();
            JsonNode pull = mapper.readTree(raw);
            String repo = pull.path("base").path("repo").path("full_name").asText("");
            String sha = pull.path("merge_commit_sha").asText("");
            if (!upstreamRepo.equalsIgnoreCase(repo) || !pull.path("merged").asBoolean()
                    || !FULL_SHA.matcher(sha).matches()) {
                return Optional.empty();
            }

            // The PR diff represents the changes proposed together, even if merged as multiple commits.
            String diff = fetch(path, DIFF);
            if (!DiffParser.parse(diff).isEmpty()) {
                log.info("GhsaCommitStrategy: got diff for {}/pull/{} at {}, size={}c",
                        upstreamRepo, number, sha, diff.length());
                return Optional.of(new PatchResult(url, sha, pull.path("title").asText(""), diff));
            }
        } catch (Exception e) {
            log.warn("GhsaCommitStrategy: failed to fetch pull request {}: {}", url, e.getMessage());
        }
        return Optional.empty();
    }

    private String fetch(String path, String mediaType) {
        return webClient.execute(client -> client.get()
                .uri(path)
                .header("Accept", mediaType)
                .retrieve()
                .bodyToMono(String.class));
    }
}
