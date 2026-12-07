package com.jvuln.patcher.strategy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.util.MavenVersionUtils;
import com.jvuln.util.OsvAdvisoryClient;
import com.jvuln.util.RequestLogContext;
import com.jvuln.util.SourceArchivePair;
import com.jvuln.util.SourceArchives;
import com.jvuln.util.SourceRepositoryUrls;
import com.jvuln.store.model.CveIntelligence.MavenCoordinate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.util.UriComponentsBuilder;

/**
 * Downloads Maven source JARs for fixedVersion and the previous version,
 * then generates a unified diff of changed Java files.
 * Completely independent of GitHub — works as long as the artifact is on Maven Central.
 */
@Component
public class MavenSourceDiffStrategy implements LocateStrategy {

    private static final Logger log = LoggerFactory.getLogger(MavenSourceDiffStrategy.class);
    private static final String CENTRAL = "https://repo1.maven.org/maven2";
    private static final String MAVEN_SEARCH = "https://search.maven.org/solrsearch/select";

    // For umbrella artifacts (e.g. org.apache.tomcat:tomcat), try these sub-artifacts
    private static final Map<String, List<String>> ARTIFACT_EXPANSIONS = new LinkedHashMap<>();
    static {
        ARTIFACT_EXPANSIONS.put("org.apache.tomcat:tomcat",
                Arrays.asList("org.apache.tomcat.embed:tomcat-embed-core",
                              "org.apache.tomcat:tomcat-catalina",
                              "org.apache.tomcat:tomcat-coyote"));
        ARTIFACT_EXPANSIONS.put("org.springframework.boot:spring-boot",
                Arrays.asList("org.springframework:spring-webmvc",
                              "org.springframework:spring-web",
                              "org.springframework:spring-core"));
        ARTIFACT_EXPANSIONS.put("com.baomidou:mybatis-plus",
                Arrays.asList("com.baomidou:mybatis-plus-extension",
                              "com.baomidou:mybatis-plus-core"));
    }

    private final HttpUtil.Client webClient;
    private final OsvAdvisoryClient advisoryClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public MavenSourceDiffStrategy(HttpUtil http) {
        this.advisoryClient = new OsvAdvisoryClient(http);
        this.webClient = http.client(builder -> builder
                .codecs(c -> c.defaultCodecs().maxInMemorySize(30 * 1024 * 1024))
                .filter(RequestLogContext.webRequestFilter())
                .defaultHeader("User-Agent", "JVuln-Platform/1.0"));
    }

    @Override
    public String name() { return "maven-source-diff"; }

    @Override
    public int priority() { return 3; }

    @Override
    public Optional<PatchResult> locate(String cveId, String sourceRepo, List<String> knownCommits)
            throws Exception {

        // Need at least groupId:artifactId and a fixedVersion from sourceRepo hint
        // sourceRepo is like "https://github.com/apache/tomcat"
        // We rely on the caller also passing any mvn coordinate in sourceRepo or we try to infer
        // This strategy is triggered when the Stage 1 data is available via ctx; here we only
        // have sourceRepo and knownCommits. We encode the Maven coordinate in sourceRepo as a fallback.
        // Real coordination: PatchAnalysisStage passes intel data through dedicated fields added below.

        return Optional.empty(); // Placeholder; actual logic is in overloaded method below
    }

    /**
     * Called by PatchAnalysisStage when sourceRepo and artifact coordinates are available.
     */
    public Optional<PatchResult> locateByArtifact(String cveId, String groupId, String artifactId,
                                                    String fixedVersion) throws Exception {
        return locateByArtifact(cveId, groupId, artifactId, null, fixedVersion);
    }

    public Optional<PatchResult> locateByArtifact(String cveId, String groupId, String artifactId,
                                                String affectedTo, String fixedVersion) throws Exception {
        if (fixedVersion == null || fixedVersion.trim().isEmpty()) {
            log.info("MavenSourceDiff: no fixedVersion, skipping");
            return Optional.empty();
        }
        boolean lookedUpAdvisory = groupId == null || groupId.isEmpty()
                || artifactId == null || artifactId.isEmpty();
        if (lookedUpAdvisory) {
            Optional<MavenCoordinate> coordinate = resolveAdvisoryCoordinate(cveId);
            if (coordinate.isPresent()) {
                groupId = coordinate.get().getGroupId();
                artifactId = coordinate.get().getArtifactId();
            }
        }
        if ((groupId == null || groupId.isEmpty()) && artifactId != null && !artifactId.isEmpty()) {
            String resolvedGroup = inferGroupId(artifactId);
            if (resolvedGroup != null && !resolvedGroup.isEmpty()) {
                log.info("MavenSourceDiff: inferred groupId={} for artifactId={}", resolvedGroup, artifactId);
                groupId = resolvedGroup;
            }
        }
        if (groupId == null || groupId.isEmpty() || artifactId == null || artifactId.isEmpty()) {
            log.info("MavenSourceDiff: missing artifact coordinates groupId={} artifactId={}", groupId, artifactId);
            return Optional.empty();
        }
        String gav = groupId + ":" + artifactId;
        List<String> candidates = new ArrayList<>();
        candidates.add(gav);
        if (ARTIFACT_EXPANSIONS.containsKey(gav)) candidates.addAll(ARTIFACT_EXPANSIONS.get(gav));

        for (String candidate : candidates) {
            String[] parts = candidate.split(":");
            if (parts.length != 2) continue;
            String g = parts[0], a = parts[1];
            try {
                Optional<PatchResult> result = locatePublishedArtifact(cveId, g, a, affectedTo, fixedVersion);
                if (result.isPresent()) return result;
            } catch (Exception e) {
                log.warn("MavenSourceDiff: artifact {} failed: {}", candidate, e.getMessage());
            }
        }
        if (!lookedUpAdvisory) {
            Optional<MavenCoordinate> coordinate = resolveAdvisoryCoordinate(cveId);
            if (coordinate.isPresent() && (!groupId.equals(coordinate.get().getGroupId())
                    || !artifactId.equals(coordinate.get().getArtifactId()))) {
                MavenCoordinate resolved = coordinate.get();
                return locatePublishedArtifact(cveId, resolved.getGroupId(), resolved.getArtifactId(), affectedTo, fixedVersion);
            }
        }
        return Optional.empty();
    }

    private Optional<MavenCoordinate> resolveAdvisoryCoordinate(String cveId) {
        try {
            Optional<MavenCoordinate> coordinate = advisoryClient.resolveMavenCoordinate(cveId);
            coordinate.ifPresent(value -> log.info("MavenSourceDiff: advisory identified {}:{} for {}",
                    value.getGroupId(), value.getArtifactId(), cveId));
            return coordinate;
        } catch (Exception e) {
            log.warn("MavenSourceDiff: advisory coordinate lookup failed for {}: {}", cveId, e.getMessage());
            return Optional.empty();
        }
    }

    private Optional<PatchResult> locatePublishedArtifact(String cveId, String groupId, String artifactId,
                                                        String affectedTo, String fixedVersion) throws Exception {
        List<String> versions = loadPublishedVersions(groupId, artifactId);
        String resolvedFixedVersion = MavenVersionUtils.resolveVersion(fixedVersion, versions);
        if (!fixedVersion.equals(resolvedFixedVersion)) {
            log.info("MavenSourceDiff: resolved version {} to published version {} for {}:{}",
                    fixedVersion, resolvedFixedVersion, groupId, artifactId);
        }
        String prevVersion = MavenVersionUtils.previousReleaseInBranch(resolvedFixedVersion, versions);
        if (prevVersion != null && MavenVersionUtils.compare(prevVersion, resolvedFixedVersion) >= 0) {
            prevVersion = null;
        }
        if (prevVersion == null) {
            log.warn("MavenSourceDiff: cannot determine previous version for {}", resolvedFixedVersion);
            return Optional.empty();
        }
        log.info("MavenSourceDiff: comparing {}:{} {} → {}", groupId, artifactId, prevVersion, resolvedFixedVersion);
        return diffArtifact(cveId, groupId, artifactId, prevVersion, resolvedFixedVersion);
    }

    private Optional<PatchResult> diffArtifact(String cveId, String groupId, String artifactId,
                                                 String prevVersion, String fixedVersion) throws Exception {
        String prevUrl  = sourcesUrl(groupId, artifactId, prevVersion);
        String fixedUrl = sourcesUrl(groupId, artifactId, fixedVersion);

        if (!urlExists(prevUrl) || !urlExists(fixedUrl)) {
            log.debug("MavenSourceDiff: sources not found for {}/{}", prevUrl, fixedUrl);
            return Optional.empty();
        }

        Path tmpDir = Files.createTempDirectory("jvuln-maven-diff-");
        try {
            Path prevDir  = tmpDir.resolve("prev");
            Path fixedDir = tmpDir.resolve("fixed");
            Files.createDirectories(prevDir);
            Files.createDirectories(fixedDir);

            byte[] beforeArchive = extractSources(prevUrl, prevDir);
            byte[] afterArchive = extractSources(fixedUrl, fixedDir);

            String diff = generateUnifiedDiff(prevDir, fixedDir, groupId, artifactId, prevVersion, fixedVersion);
            if (diff == null || !diff.contains("diff --git")) {
                log.info("MavenSourceDiff: no Java file differences found for {}", artifactId);
                return Optional.empty();
            }

            String locateNote = "对比 " + prevVersion + " 和 " + fixedVersion + " 的代码差异";
            log.info("MavenSourceDiff: generated diff for {}:{}, size={}c", groupId, artifactId, diff.length());
            PatchResult result = new PatchResult(null, null, locateNote, diff);
            result.setSources(new SourceArchivePair("maven-versions", groupId, artifactId,
                    new SourceArchivePair.Archive(prevVersion, prevVersion, prevUrl, beforeArchive, false),
                    new SourceArchivePair.Archive(fixedVersion, fixedVersion, fixedUrl, afterArchive, false)));
            return Optional.of(result);
        } finally {
            com.jvuln.util.FileTrees.delete(tmpDir);
        }
    }

    private String sourcesUrl(String groupId, String artifactId, String version) {
        String groupPath = groupId.replace('.', '/');
        return CENTRAL + "/" + groupPath + "/" + artifactId + "/" + version
                + "/" + artifactId + "-" + version + "-sources.jar";
    }

    private boolean urlExists(String url) {
        try {
            String head = webClient.execute(client -> client.head().uri(url).retrieve().toBodilessEntity())
                    .getStatusCode().is2xxSuccessful() ? "ok" : "fail";
            return "ok".equals(head);
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] extractSources(String jarUrl, Path destDir) throws Exception {
        byte[] bytes = webClient.execute(client -> client.get().uri(jarUrl)
                .retrieve().bodyToMono(byte[].class));
        SourceArchives.extract(bytes, destDir, false);
        return bytes;
    }

    public String diffSources(Path before, Path after, String beforeRevision, String afterRevision) throws Exception {
        return generateUnifiedDiff(before, after, "source", "snapshot", beforeRevision, afterRevision);
    }

    public List<String> publishedVersions(String groupId, String artifactId) {
        return loadPublishedVersions(groupId, artifactId);
    }

    public String resolveSourceRepository(String groupId, String artifactId, String fixedVersion) throws Exception {
        if (groupId == null || artifactId == null || fixedVersion == null) return "";
        String version = MavenVersionUtils.resolveVersion(fixedVersion, loadPublishedVersions(groupId, artifactId));
        String pomUrl = sourcesUrl(groupId, artifactId, version).replace("-sources.jar", ".pom");
        String pom = webClient.execute(client -> client.get().uri(pomUrl).retrieve().bodyToMono(String.class));
        return pom == null ? "" : SourceRepositoryUrls.fromPom(pom);
    }

    private String generateUnifiedDiff(Path prevDir, Path fixedDir,
                                       String groupId, String artifactId,
                                       String prevVersion, String fixedVersion) throws Exception {
        return com.jvuln.util.JavaSourceDiff.between(prevDir, fixedDir);
    }

    private List<String> loadPublishedVersions(String groupId, String artifactId) {
        if (artifactId == null || artifactId.isEmpty()) return Collections.emptyList();
        if ((groupId == null || groupId.isEmpty()) && artifactId != null && !artifactId.isEmpty()) {
            groupId = inferGroupId(artifactId);
        }
        if (groupId == null || groupId.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            String groupPath = groupId.replace('.', '/');
            String metaUrl = CENTRAL + "/" + groupPath + "/" + artifactId + "/maven-metadata.xml";
            String xml = webClient.execute(client -> client.get().uri(metaUrl)
                    .retrieve().bodyToMono(String.class));
            if (xml != null) {
                return parseVersionsFromMetadata(xml);
            }
        } catch (Exception e) {
            log.debug("MavenSourceDiff: metadata lookup failed: {}", e.getMessage());
        }
        return Collections.emptyList();
    }

    /**
     * Given the last affected version string from advisory (e.g. "<= 5.8.19" or "< 5.8.20"),
     * returns the expected fixed version from Maven Central.
     * Returns null if it cannot be determined.
     */
    public String inferFixedVersion(String groupId, String artifactId, String affectedTo) {
        if (affectedTo == null || affectedTo.trim().isEmpty()) return null;
        String trimmed = affectedTo.trim();
        // "< X" means X is already the fixed version
        if (trimmed.startsWith("< ")) {
            return MavenVersionUtils.resolveVersion(trimmed.substring(2).trim(),
                    loadPublishedVersions(groupId, artifactId));
        }
        // "<= X" means the fix is the next version after X
        String lastAffected;
        if (trimmed.startsWith("<= ")) {
            lastAffected = trimmed.substring(3).trim();
        } else {
            // Best-effort: extract version-like token
            Matcher m = Pattern.compile("[\\d]+(?:\\.[\\d]+)+").matcher(trimmed);
            if (!m.find()) return null;
            lastAffected = m.group();
        }
        return inferNextVersion(groupId, artifactId, lastAffected);
    }

    /** Returns the version immediately after {@code lastAffected} in Maven Central metadata. */
    public String inferNextVersion(String groupId, String artifactId, String lastAffected) {
        List<String> versions = loadPublishedVersions(groupId, artifactId);
        String resolvedAffected = MavenVersionUtils.resolveVersion(lastAffected, versions);
        int idx = versions.indexOf(resolvedAffected);
        if (idx >= 0 && idx + 1 < versions.size()) {
            return versions.get(idx + 1);
        }
        return null;
    }

    private List<String> parseVersionsFromMetadata(String xml) {
        List<String> versions = new ArrayList<>();
        Pattern vp = Pattern.compile("<version>([^<]+)</version>");
        Matcher m = vp.matcher(xml);
        while (m.find()) versions.add(m.group(1).trim());
        return versions;
    }

    private String inferGroupId(String artifactId) {
        try {
            URI searchUri = UriComponentsBuilder.fromHttpUrl(MAVEN_SEARCH)
                    .queryParam("q", "a:\"" + artifactId + "\"")
                    .queryParam("rows", 10)
                    .queryParam("wt", "json")
                    .build()
                    .encode()
                    .toUri();
            String json = webClient.execute(client -> client.get()
                    .uri(searchUri)
                    .retrieve()
                    .bodyToMono(String.class));
            if (json == null || json.isEmpty()) {
                return null;
            }
            JsonNode docs = mapper.readTree(json).path("response").path("docs");
            if (!docs.isArray() || docs.isEmpty()) {
                return null;
            }
            Set<String> groups = new LinkedHashSet<>();
            for (JsonNode doc : docs) {
                String candidateArtifact = doc.path("a").asText("");
                if (artifactId.equals(candidateArtifact)) {
                    String candidateGroup = doc.path("g").asText("");
                    if (!candidateGroup.isEmpty()) groups.add(candidateGroup);
                }
            }
            if (groups.size() == 1) return groups.iterator().next();
            log.debug("MavenSourceDiff: artifact {} has no unique Maven group: {}", artifactId, groups);
            return null;
        } catch (Exception e) {
            log.debug("MavenSourceDiff: groupId lookup failed for {}: {}", artifactId, e.getMessage());
            return null;
        }
    }

}
