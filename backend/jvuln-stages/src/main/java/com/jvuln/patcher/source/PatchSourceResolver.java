package com.jvuln.patcher.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.patcher.strategy.LocateStrategy.PatchResult;
import com.jvuln.patcher.strategy.MavenSourceDiffStrategy;
import com.jvuln.patcher.strategy.AiPatchSearchStrategy.AiEnrichment;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.store.model.SourceSnapshotPair;
import com.jvuln.util.MavenVersionUtils;
import com.jvuln.util.OsvAdvisoryClient;
import com.jvuln.util.RequestLogContext;
import com.jvuln.util.SourceArchivePair;
import com.jvuln.util.SourceSnapshots;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** All patch strategies converge here; a diff alone can never complete Stage 2. */
@Component
public class PatchSourceResolver {
    private static final Pattern REPO = Pattern.compile("^https?://(?:www\\.)?github\\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)(?:/.*)?$");
    private static final Pattern SHA = Pattern.compile("[a-fA-F0-9]{40}");
    private final MavenSourceDiffStrategy maven;
    private final HttpUtil.Client api;
    private final HttpUtil.Client archives;
    private final OsvAdvisoryClient osv;
    private final ObjectMapper mapper;

    public PatchSourceResolver(MavenSourceDiffStrategy maven, HttpUtil http, ObjectMapper mapper,
                               @Value("${jvuln.github.token:}") String token) {
        this.maven = maven;
        this.mapper = mapper;
        this.osv = new OsvAdvisoryClient(http);
        this.api = http.client(builder -> {
            builder.baseUrl("https://api.github.com").defaultHeader("Accept", "application/vnd.github+json")
                    .defaultHeader("User-Agent", "JVuln-Platform/1.0")
                    .codecs(c -> c.defaultCodecs().maxInMemorySize(4 * 1024 * 1024))
                    .filter(RequestLogContext.webRequestFilter());
            if (token != null && !token.trim().isEmpty()) builder.defaultHeader("Authorization", "Bearer " + token.trim());
        });
        this.archives = http.client(true, builder -> builder
                .codecs(c -> c.defaultCodecs().maxInMemorySize(128 * 1024 * 1024))
                .defaultHeader("User-Agent", "JVuln-Platform/1.0")
                .filter(RequestLogContext.webRequestFilter()));
    }

    public Resolution acquire(PipelineContext ctx, PatchResult patch, Object intelligence, AiEnrichment hints)
            throws Exception {
        List<String> failures = new ArrayList<>();
        JsonNode intel = mapper.valueToTree(intelligence);
        if (patch != null && patch.getSources() != null) {
            return new Resolution(patch, SourceSnapshots.persist(ctx.getWorkspacePath(), patch.getSources()));
        }
        if (patch != null) {
            String repository = repository(patch.getCommitUrl());
            if (repository != null && patch.getCommitHash() != null && patch.getCommitHash().matches("[a-fA-F0-9]{7,40}")) {
                try {
                    ctx.reportProgress("Downloading patch commit and parent source snapshots");
                    JsonNode commit = json("/repos/" + repository + "/commits/" + patch.getCommitHash());
                    String after = fullSha(commit.path("sha").asText());
                    if (!after.startsWith(patch.getCommitHash().toLowerCase(Locale.ROOT))) {
                        throw new IOException("Commit API returned a different source revision");
                    }
                    String before = fullSha(commit.path("parents").path(0).path("sha").asText());
                    SourceArchivePair pair = new SourceArchivePair("github-commit", null, null,
                            githubArchive(repository, before, null), githubArchive(repository, after, null));
                    return persistAndDiff(ctx, pair, patch.getCommitUrl(), patch.getCommitMessage(), "commit-source-snapshots");
                } catch (Exception error) {
                    checkCancelled(ctx, error);
                    failures.add("Commit source snapshots: " + error.getMessage());
                }
            }
        }

        String group = choose(hints == null ? null : hints.getGroupId(), intel.path("artifact").path("groupId").asText());
        String artifact = choose(hints == null ? null : hints.getArtifactId(), intel.path("artifact").path("artifactId").asText());
        String affected = choose(hints == null ? null : hints.getAffectedTo(), intel.path("affectedVersions").path("to").asText());
        String repoUrl = choose(hints == null ? null : hints.getSourceRepo(), intel.path("sourceRepo").asText());
        if ((repoUrl == null || repoUrl.isEmpty()) && patch != null && repository(patch.getCommitUrl()) != null) {
            repoUrl = "https://github.com/" + repository(patch.getCommitUrl());
        }
        LinkedHashSet<String> fixes = new LinkedHashSet<>();
        add(fixes, hints == null ? null : hints.getFixedVersion());
        add(fixes, intel.path("fixedVersion").asText());
        for (JsonNode fix : intel.path("fixedVersions")) add(fixes, fix.asText());
        if (fixes.isEmpty()) add(fixes, maven.inferFixedVersion(group, artifact, affected));

        List<VersionHint> candidates = new ArrayList<>();
        for (String fix : fixes) candidates.add(new VersionHint(group, artifact, affected, fix));
        try {
            JsonNode advisory = mapper.readTree(osv.fetch(ctx.getCveId()));
            addAdvisoryCandidates(candidates, advisory);
        } catch (Exception error) {
            checkCancelled(ctx, error);
            failures.add("Advisory version lookup: " + error.getMessage());
        }
        int attempts = 0;
        Set<String> attempted = new LinkedHashSet<>();
        for (VersionHint candidate : candidates) {
            if (!attempted.add(candidate.key()) || ++attempts > 12) continue;
            try {
                ctx.reportProgress("Downloading vulnerable and fixed Maven sources: " + candidate.artifact + " " + candidate.fixed);
                Optional<PatchResult> located = maven.locateByArtifact(ctx.getCveId(), candidate.group,
                        candidate.artifact, candidate.affected, candidate.fixed);
                if (located.isPresent() && located.get().getSources() != null) {
                    PatchResult result = located.get();
                    result.setStrategyName("maven-source-fallback");
                    return new Resolution(result, SourceSnapshots.persist(ctx.getWorkspacePath(), result.getSources()));
                }
                failures.add("Maven sources unavailable for " + candidate.key());
            } catch (Exception error) {
                checkCancelled(ctx, error);
                failures.add("Maven sources " + candidate.key() + ": " + error.getMessage());
            }
        }

        String repository = repository(repoUrl);
        if (repository != null && !candidates.isEmpty()) {
            try {
                ctx.reportProgress("Trying upstream release tags for source-version fallback");
                Map<String, String[]> tags = releaseTags(repository);
                for (VersionHint candidate : candidates) {
                    String fixed = MavenVersionUtils.resolveVersion(candidate.fixed, new ArrayList<>(tags.keySet()));
                    String before = MavenVersionUtils.previousReleaseInBranch(fixed, new ArrayList<>(tags.keySet()));
                    if (!tags.containsKey(fixed) || before == null || !tags.containsKey(before)) continue;
                    SourceArchivePair pair = new SourceArchivePair("github-release-tags", candidate.group, candidate.artifact,
                            githubArchive(repository, tags.get(before)[1], before),
                            githubArchive(repository, tags.get(fixed)[1], fixed));
                    return persistAndDiff(ctx, pair, repoUrl, "Compare releases " + before + " -> " + fixed,
                            "release-source-fallback");
                }
                failures.add("No matching vulnerable/fixed upstream release tags");
            } catch (Exception error) {
                checkCancelled(ctx, error);
                failures.add("Upstream release sources: " + error.getMessage());
            }
        }
        throw new IOException("Stage 2 stopped: complete before/after Java sources could not be obtained. "
                + String.join("; ", failures));
    }

    private Resolution persistAndDiff(PipelineContext ctx, SourceArchivePair pair, String url, String message,
                                      String strategy) throws Exception {
        SourceSnapshotPair snapshots = SourceSnapshots.persist(ctx.getWorkspacePath(), pair);
        String diff = maven.diffSources(snapshots.before, snapshots.after, pair.before.revision, pair.after.revision);
        if (diff == null || !diff.contains("diff --git")) throw new IOException("Source snapshots have no Java changes");
        boolean commit = "github-commit".equals(pair.origin);
        PatchResult result = new PatchResult(commit ? url : null, commit ? pair.after.revision : null, message, diff);
        result.setSources(pair);
        result.setStrategyName(strategy);
        return new Resolution(result, snapshots);
    }

    private void addAdvisoryCandidates(List<VersionHint> candidates, JsonNode advisory) {
        if (advisory == null) return;
        for (JsonNode affected : advisory.path("affected")) {
            if (!"Maven".equalsIgnoreCase(affected.path("package").path("ecosystem").asText())) continue;
            String[] coordinate = affected.path("package").path("name").asText().split(":");
            if (coordinate.length != 2) continue;
            for (JsonNode range : affected.path("ranges")) {
                for (JsonNode event : range.path("events")) {
                    String fixed = event.path("fixed").asText("");
                    if (fixed.isEmpty()) continue;
                    List<String> versions = new ArrayList<>();
                    for (JsonNode version : affected.path("versions")) versions.add(version.asText());
                    String before = MavenVersionUtils.previousRelease(fixed, versions, null);
                    candidates.add(new VersionHint(coordinate[0], coordinate[1], before == null ? "< " + fixed : before, fixed));
                }
            }
        }
    }

    private Map<String, String[]> releaseTags(String repository) throws Exception {
        Map<String, String[]> tags = new LinkedHashMap<>();
        for (int page = 1; page <= 5; page++) {
            JsonNode records = json("/repos/" + repository + "/tags?per_page=100&page=" + page);
            if (!records.isArray()) break;
            for (JsonNode record : records) {
                String name = record.path("name").asText();
                Matcher version = Pattern.compile("(?:^|[^0-9])([0-9]+(?:[._][0-9]+)+(?:\\.(?:Final|RELEASE))?)$").matcher(name);
                if (version.find()) {
                    String value = version.group(1).replace('_', '.');
                    tags.putIfAbsent(value, new String[]{name, fullSha(record.path("commit").path("sha").asText())});
                }
            }
            if (records.size() < 100) break;
        }
        return tags;
    }

    private SourceArchivePair.Archive githubArchive(String repository, String sha, String version) {
        String url = "https://codeload.github.com/" + repository + "/zip/" + sha;
        byte[] bytes = archives.execute(client -> client.get().uri(url).retrieve().bodyToMono(byte[].class));
        return new SourceArchivePair.Archive(sha, version, url, bytes, true);
    }

    private JsonNode json(String path) throws Exception {
        String response = api.execute(client -> client.get().uri(path).retrieve().bodyToMono(String.class));
        return mapper.readTree(response);
    }

    private String repository(String url) {
        Matcher match = REPO.matcher(url == null ? "" : url);
        return match.matches() ? match.group(1).replaceFirst("\\.git$", "") : null;
    }

    private String fullSha(String sha) throws IOException {
        if (!SHA.matcher(sha).matches()) throw new IOException("Source revision is not an immutable full commit SHA");
        return sha;
    }

    private void checkCancelled(PipelineContext ctx, Exception error) throws Exception {
        if (ctx.isCancelled() || Thread.currentThread().isInterrupted()) throw error;
    }

    private String choose(String preferred, String fallback) {
        return preferred != null && !preferred.trim().isEmpty() ? preferred.trim() : fallback;
    }

    private void add(Set<String> values, String value) {
        if (value != null && !value.trim().isEmpty()) values.add(value.trim());
    }

    private static final class VersionHint {
        final String group, artifact, affected, fixed;
        VersionHint(String group, String artifact, String affected, String fixed) {
            this.group = group; this.artifact = artifact; this.affected = affected; this.fixed = fixed;
        }
        String key() { return group + ":" + artifact + ":" + affected + " -> " + fixed; }
    }

    public static final class Resolution {
        public final PatchResult patch;
        public final SourceSnapshotPair snapshots;
        public Resolution(PatchResult patch, SourceSnapshotPair snapshots) { this.patch = patch; this.snapshots = snapshots; }
    }
}
