package com.jvuln.patcher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.patcher.analyzer.*;
import com.jvuln.patcher.source.PatchSourceResolver;
import com.jvuln.store.model.SourceSnapshotPair;
import com.jvuln.util.SourceRepositoryUrls;
import com.jvuln.patcher.strategy.AiPatchSearchStrategy;
import com.jvuln.patcher.strategy.AiPatchSearchStrategy.AiEnrichment;
import com.jvuln.patcher.strategy.AiPatchSearchStrategy.AiPatchOutcome;
import com.jvuln.patcher.strategy.LocateStrategy;
import com.jvuln.patcher.strategy.MavenSourceDiffStrategy;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.pipeline.model.StageResult;
import com.jvuln.pipeline.stage.Stage;
import com.jvuln.store.model.CodeAnalysisResult;
import com.jvuln.store.model.CveIntelligence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 2: Patch Locating + Code Analysis
 * Merges patch location and code analysis into a single patch-analysis stage to reduce overhead
 * and improve pipeline efficiency.
 */
@Component
public class PatchAnalysisStage implements Stage {

    private static final Logger log = LoggerFactory.getLogger(PatchAnalysisStage.class);

    // Patch locating components
    private final List<LocateStrategy> strategies;
    private final MavenSourceDiffStrategy mavenStrategy;
    private final AiPatchSearchStrategy aiStrategy;

    // Code analysis components
    private final DiffRelevanceFilter relevanceFilter;
    private final AnalysisRelevanceFilter analysisRelevanceFilter;
    private final AnalysisLayerClassifier analysisLayerClassifier;
    private final VulnerabilityFactResolver factResolver;
    private final PatchSourceResolver sourceResolver;
    private final SourceCodeAnalyzer sourceAnalyzer;

    private final ObjectMapper mapper = new ObjectMapper();

    public PatchAnalysisStage(List<LocateStrategy> strategies,
                              MavenSourceDiffStrategy mavenStrategy,
                              AiPatchSearchStrategy aiStrategy,
                              DiffRelevanceFilter relevanceFilter,
                              AnalysisRelevanceFilter analysisRelevanceFilter,
                              AnalysisLayerClassifier analysisLayerClassifier,
                              VulnerabilityFactResolver factResolver,
                              PatchSourceResolver sourceResolver, SourceCodeAnalyzer sourceAnalyzer) {
        this.aiStrategy = aiStrategy;
        this.mavenStrategy = mavenStrategy;
        this.strategies = new ArrayList<>(strategies);
        this.strategies.sort(Comparator.comparingInt(LocateStrategy::priority));
        this.relevanceFilter = relevanceFilter;
        this.analysisRelevanceFilter = analysisRelevanceFilter;
        this.analysisLayerClassifier = analysisLayerClassifier;
        this.factResolver = factResolver;
        this.sourceResolver = sourceResolver;
        this.sourceAnalyzer = sourceAnalyzer;
    }

    @Override
    public int number() {
        return 2;
    }

    @Override
    public String name() {
        return "Patch Analysis";
    }

    @Override
    public StageResult execute(PipelineContext ctx) throws Exception {
        String cveId = ctx.getCveId();
        Files.deleteIfExists(ctx.getWorkspaceManager().getStageFile(cveId, 2));
        Files.deleteIfExists(ctx.getWorkspacePath().resolve("patches/relevant.diff"));
        ctx.getCompletedStages().remove(2);
        LlmConversationContext.setRelevantDiff(null);
        ctx.reportProgress("Starting patch locating and analysis for " + cveId);

        // ========== PART 1: PATCH LOCATING ==========
        StageResult stage1 = ctx.getCompletedStages().get(1);
        if (stage1 == null || stage1.getData() == null) {
            return StageResult.failure(2, name(), "Stage 1 data not available");
        }

        // Extract Stage 1 data
        Object stage1Data = stage1.getData();
        String sourceRepo = extractString(stage1Data, "sourceRepo");
        String groupId = extractNestedString(stage1Data, "artifact", "groupId");
        String artifactId = extractNestedString(stage1Data, "artifact", "artifactId");
        String fixedVersion = extractString(stage1Data, "fixedVersion");
        String affectedTo = extractNestedString(stage1Data, "affectedVersions", "to");
        String description = extractString(stage1Data, "description");
        List<String> knownCommits = extractCommits(stage1Data);
        List<String> articleUrls = extractArticleUrls(stage1Data);
        String referenceAnalysis = extractReferenceAnalysis(stage1Data);

        String effectiveSourceRepo = sourceRepo;
        String effectiveGroupId = groupId;
        String effectiveArtifactId = artifactId;
        String effectiveAffectedTo = affectedTo;
        String effectiveFixed = (fixedVersion != null && !fixedVersion.isEmpty()) ? fixedVersion : null;

        log.info("Patch Analysis Stage: sourceRepo={} artifact={}:{} fixed={} commits={}",
                sourceRepo, groupId, artifactId, fixedVersion, knownCommits.size());

        // Try to locate patch
        PatchLocation location = locatePatch(ctx, cveId, effectiveSourceRepo,
                effectiveGroupId, effectiveArtifactId, effectiveAffectedTo, effectiveFixed,
                description, knownCommits, articleUrls, referenceAnalysis);

        PatchSourceResolver.Resolution sources;
        try {
            sources = sourceResolver.acquire(ctx, location.patch, stage1Data, location.hints);
        } catch (Exception error) {
            com.jvuln.util.ValueUtils.rethrowIfInterrupted(error, "Source acquisition cancelled");
            return StageResult.failure(2, name(), com.jvuln.util.ValueUtils.errorMessage(error, 6000));
        }
        LocateStrategy.PatchResult patchResult = sources.patch;
        stage1Data = com.jvuln.util.SourceSnapshots.alignIntelligence(stage1Data,
                Collections.singletonMap("sourceSnapshots", sources.snapshots.metadata(ctx.getWorkspacePath())));

        String rawDiff = patchResult.getRawDiff();
        String strategyName = patchResult.getStrategyName();
        ctx.reportProgress("Found patch via " + strategyName + ", analyzing code changes");

        // ========== PART 2: CODE ANALYSIS ==========
        CodeAnalysisOutput analysisOutput = analyzeCode(ctx, cveId, rawDiff,
                stage1Data, patchResult, sources.snapshots);
        if (analysisOutput.results.isEmpty()) {
            ctx.reportProgress("No relevant patch files found; stopping patch analysis");
            String reason = analysisOutput.traditionalFileCount == 0
                    ? "No Java files were found in the candidate fix"
                    : "All files in the candidate fix were judged irrelevant to the CVE";
            return StageResult.failure(2, name(),
                    reason);
        }

        // ========== BUILD COMBINED RESULT ==========
        Map<String, Object> combinedResult = buildCombinedResult(
                cveId, stage1Data, referenceAnalysis, patchResult, analysisOutput, strategyName);
        combinedResult.put("sourceSnapshots", sources.snapshots.metadata(ctx.getWorkspacePath()));
        combinedResult.put("callGraphs", analysisOutput.graphs.relatedGraphs(analysisOutput.results));

        // Save results
        ctx.getWorkspaceManager().writeStageData(cveId, 2, combinedResult);
        ctx.getWorkspaceManager().writeDiff(cveId, rawDiff);

        // Persist relevant-file diff and expose it to Stage 3/4 LLM calls
        if (analysisOutput.relevantDiff != null && !analysisOutput.relevantDiff.trim().isEmpty()) {
            ctx.getWorkspaceManager().writeRelevantDiff(cveId, analysisOutput.relevantDiff);
            LlmConversationContext.setRelevantDiff(analysisOutput.relevantDiff);
        }

        ctx.reportProgress("Patch analysis complete: " + analysisOutput.filteredFileCount
                + " relevant file(s) analyzed");

        return StageResult.success(2, name(), combinedResult);
    }

    // ========== PATCH LOCATING METHODS ==========

    private PatchLocation locatePatch(PipelineContext ctx, String cveId,
                                                    String sourceRepo, String groupId, String artifactId,
                                                    String affectedTo, String fixedVersion,
                                                    String description, List<String> knownCommits,
                                                    List<String> articleUrls,
                                                    String referenceAnalysis) throws Exception {
        String repository = SourceRepositoryUrls.repository(sourceRepo);
        sourceRepo = repository.isEmpty() ? null : repository;
        if (sourceRepo == null && groupId != null && artifactId != null && fixedVersion != null) {
            try {
                ctx.reportProgress("Resolving affected component repository from Maven SCM metadata");
                repository = SourceRepositoryUrls.repository(mavenStrategy.resolveSourceRepository(groupId, artifactId, fixedVersion));
                if (!repository.isEmpty()) {
                    sourceRepo = repository;
                    ctx.reportProgress("Resolved source repository: " + sourceRepo);
                }
            } catch (Exception error) {
                com.jvuln.util.ValueUtils.rethrowIfInterrupted(error, "Repository resolution cancelled");
                log.warn("Component SCM lookup failed: {}", error.getMessage());
            }
        }
        // Phase 1: try commit-based strategies
        for (LocateStrategy strategy : strategies) {
            if (strategy instanceof MavenSourceDiffStrategy) continue;
            ctx.reportProgress("Trying strategy: " + strategy.name());
            try {
                Optional<LocateStrategy.PatchResult> result =
                        strategy.locate(cveId, sourceRepo, knownCommits);
                if (result.isPresent()) {
                    LocateStrategy.PatchResult pr = result.get();
                    pr.setStrategyName(strategy.name());
                    return new PatchLocation(pr, null);
                }
            } catch (Exception e) {
                log.warn("Strategy {} failed: {}", strategy.name(), e.getMessage());
            }
        }

        // Phase 2: Maven source JAR diff
        String effectiveFixed = fixedVersion;
        if (effectiveFixed == null && artifactId != null && !artifactId.isEmpty()
                && affectedTo != null && !affectedTo.isEmpty()) {
            effectiveFixed = mavenStrategy.inferFixedVersion(groupId, artifactId, affectedTo);
            if (effectiveFixed != null) {
                log.info("Patch Analysis Stage: inferred fixedVersion={} from affectedTo='{}'",
                        effectiveFixed, affectedTo);
            }
        }
        if (artifactId != null && !artifactId.isEmpty() && effectiveFixed != null) {
            ctx.reportProgress("Trying strategy: maven-source-diff");
            try {
                Optional<LocateStrategy.PatchResult> result =
                        mavenStrategy.locateByArtifact(cveId, groupId, artifactId, affectedTo, effectiveFixed);
                if (result.isPresent()) {
                    LocateStrategy.PatchResult pr = result.get();
                    pr.setStrategyName("maven-source-diff");
                    return new PatchLocation(pr, null);
                }
            } catch (Exception e) {
                log.warn("MavenSourceDiff failed: {}", e.getMessage());
            }
        }

        // Phase 3: AI-guided search
        ctx.reportProgress("Trying strategy: ai-patch-search");
        try {
            Optional<AiPatchOutcome> result = aiStrategy.locateWithAiHints(
                    cveId, sourceRepo, groupId, artifactId,
                    description, affectedTo, effectiveFixed, articleUrls, referenceAnalysis);
            if (result.isPresent()) {
                AiPatchOutcome outcome = result.get();
                if (outcome.getPatchResult() != null) {
                    LocateStrategy.PatchResult pr = outcome.getPatchResult();
                    pr.setStrategyName("ai-patch-search");
                    return new PatchLocation(pr, outcome.getEnrichment());
                }
                return new PatchLocation(null, outcome.getEnrichment());
            }
        } catch (Exception e) {
            log.warn("AiPatchSearch failed: {}", e.getMessage());
        }

        return new PatchLocation(null, null);
    }

    private static final class PatchLocation {
        final LocateStrategy.PatchResult patch;
        final AiEnrichment hints;
        PatchLocation(LocateStrategy.PatchResult patch, AiEnrichment hints) { this.patch = patch; this.hints = hints; }
    }

    // ========== CODE ANALYSIS METHODS ==========

    private CodeAnalysisOutput analyzeCode(PipelineContext ctx, String cveId, String rawDiff,
                                           Object stage1Data, LocateStrategy.PatchResult patchResult, SourceSnapshotPair snapshots)
            throws Exception {
        List<JavaFileChange> fileChanges = DiffParser.javaChanges(rawDiff);
        fileChanges.removeIf(change -> !com.jvuln.util.JavaSourceFiles.isProductionPath(change.filePath));

        if (fileChanges.isEmpty()) {
            log.warn("No Java file changes found in diff, returning empty analysis");
            return new CodeAnalysisOutput(Collections.emptyList(), 0, 0, Collections.emptyList(), null, null);
        }

        // Pre-filter to avoid obvious noise
        String cveDescription = extractString(stage1Data, "description");
        String groupId = extractNestedString(stage1Data, "artifact", "groupId");
        String artifactId = extractNestedString(stage1Data, "artifact", "artifactId");
        String affectedComponent = (groupId != null && artifactId != null)
                ? groupId + ":" + artifactId : null;

        List<JavaFileChange> candidates = relevanceFilter.preFilterOnly(fileChanges, cveDescription);
        if (candidates.isEmpty()) {
            candidates = fileChanges;
        }

        ctx.reportProgress("Analyzing " + candidates.size() + " Java file(s)");

        SourceCodeAnalyzer.Analysis graphs = sourceAnalyzer.analyze(ctx, snapshots, candidates);
        List<CodeAnalysisResult> traditionalResults = graphs.results;

        // AI filtering and classification
        String referenceAnalysis = extractReferenceAnalysis(stage1Data);
        AnalysisRelevanceFilter.FilterResult filterResult = analysisRelevanceFilter.filterWithDecisions(
                cveId, cveDescription, affectedComponent, patchResult, traditionalResults, candidates,
                referenceAnalysis);
        List<CodeAnalysisResult> results = analysisLayerClassifier.classify(filterResult.filtered);

        String relevantDiff = buildRelevantDiff(filterResult.filtered, candidates);

        return new CodeAnalysisOutput(results, traditionalResults.size(), results.size(),
                filterResult.decisions, relevantDiff, graphs);
    }

    /** Concatenate the full diff of files judged relevant, in filtered order. */
    private String buildRelevantDiff(List<CodeAnalysisResult> relevant, List<JavaFileChange> candidates) {
        if (relevant == null || relevant.isEmpty() || candidates == null || candidates.isEmpty()) {
            return null;
        }
        Map<String, String> diffByFile = new LinkedHashMap<>();
        for (JavaFileChange change : candidates) {
            if (change.filePath == null || change.rawSection == null) {
                continue;
            }
            diffByFile.put(change.filePath, change.rawSection);
            String shortName = shortName(change.filePath);
            diffByFile.putIfAbsent(shortName, change.rawSection);
        }
        StringBuilder sb = new StringBuilder();
        for (CodeAnalysisResult result : relevant) {
            String diff = diffByFile.get(result.getFileName());
            if (diff == null) {
                diff = diffByFile.get(shortName(result.getFileName()));
            }
            if (diff == null || diff.trim().isEmpty()) {
                continue;
            }
            if (sb.length() == 0) {
                sb.append("# Relevant patch file diffs (judged relevant to this CVE in Stage 2)\n");
            }
            sb.append("\n").append(diff.trim()).append("\n");
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private String shortName(String fileName) {
        if (fileName == null) {
            return "";
        }
        int idx = fileName.lastIndexOf('/');
        return idx >= 0 ? fileName.substring(idx + 1) : fileName;
    }

    private String extractReferenceAnalysis(Object data) {
        try {
            JsonNode node = mapper.valueToTree(data).path("referenceAnalysis");
            return node.isMissingNode() ? "{}" : mapper.writeValueAsString(node);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static class CodeAnalysisOutput {
        final List<CodeAnalysisResult> results;
        final int traditionalFileCount;
        final int filteredFileCount;
        final List<AnalysisRelevanceFilter.FileDecision> fileDecisions;
        final String relevantDiff;
        final SourceCodeAnalyzer.Analysis graphs;

        CodeAnalysisOutput(List<CodeAnalysisResult> results, int traditional, int filtered,
                           List<AnalysisRelevanceFilter.FileDecision> fileDecisions,
                           String relevantDiff, SourceCodeAnalyzer.Analysis graphs) {
            this.results = results;
            this.traditionalFileCount = traditional;
            this.filteredFileCount = filtered;
            this.fileDecisions = fileDecisions;
            this.relevantDiff = relevantDiff;
            this.graphs = graphs;
        }
    }

    private Map<String, Object> buildCombinedResult(String cveId, Object stage1Data,
                                                     String referenceAnalysis,
                                                     LocateStrategy.PatchResult patchResult,
                                                     CodeAnalysisOutput analysisOutput,
                                                     String strategyName) throws Exception {
        // Build patch info
        List<PatchInfo.FileDiff> diffs = DiffParser.parse(patchResult.getRawDiff());
        List<PatchInfo.PatchFile> files = new ArrayList<>();
        for (PatchInfo.FileDiff diff : diffs) {
            files.add(new PatchInfo.PatchFile(diff.getFilePath(), diff.getChangeType()));
        }

        PatchInfo patchInfo = new PatchInfo(
                patchResult.getCommitHash(),
                patchResult.getCommitMessage(),
                "",
                files,
                patchResult.getRawDiff(),
                strategyName
        );

        // Build patch scope from file changes
        List<Map<String, Object>> patchScope = new ArrayList<>();
        for (PatchInfo.PatchFile file : files) {
            Map<String, Object> fileMap = new LinkedHashMap<>();
            fileMap.put("filePath", file.getFilePath());
            fileMap.put("changeType", file.getChangeType());
            patchScope.add(fileMap);
        }

        // Calculate CWE match count
        int totalCwe = 0;
        for (CodeAnalysisResult r : analysisOutput.results) {
            totalCwe += r.getCweMatches().size();
        }

        // Build combined result
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("patchInfo", patchInfo);
        result.put("patchScope", patchScope);
        result.put("analyzedFiles", analysisOutput.results);
        result.put("layerSummary", analysisLayerClassifier.summarize(analysisOutput.results));
        result.put("traditionalAnalyzedFileCount", analysisOutput.traditionalFileCount);
        result.put("filteredAnalyzedFileCount", analysisOutput.filteredFileCount);
        result.put("totalCweMatches", totalCwe);
        result.put("fileDecisions", analysisOutput.fileDecisions);
        Map<String, Object> patchScopeData = new LinkedHashMap<>();
        patchScopeData.put("files", patchScope);
        result.put("vulnerabilityFacts", factResolver.resolve(cveId, stage1Data,
                patchScopeData, analysisOutput.results, referenceAnalysis));

        return result;
    }

    // ========== STAGE 1 DATA EXTRACTION HELPERS ==========

    private String extractString(Object data, String field) {
        if (data instanceof CveIntelligence) {
            CveIntelligence intel = (CveIntelligence) data;
            if ("sourceRepo".equals(field)) return intel.getSourceRepo();
            if ("fixedVersion".equals(field)) return intel.getFixedVersion();
            if ("description".equals(field)) return intel.getDescription();
        }
        try {
            JsonNode node = mapper.valueToTree(data);
            return node.path(field).asText(null);
        } catch (Exception e) {
            return null;
        }
    }

    private String extractNestedString(Object data, String parent, String field) {
        if (data instanceof CveIntelligence) {
            CveIntelligence intel = (CveIntelligence) data;
            if ("artifact".equals(parent) && intel.getArtifact() != null) {
                if ("groupId".equals(field)) return intel.getArtifact().getGroupId();
                if ("artifactId".equals(field)) return intel.getArtifact().getArtifactId();
            }
            if ("affectedVersions".equals(parent) && intel.getAffectedVersions() != null) {
                if ("to".equals(field)) return intel.getAffectedVersions().getTo();
            }
        }
        try {
            JsonNode node = mapper.valueToTree(data);
            return node.path(parent).path(field).asText(null);
        } catch (Exception e) {
            return null;
        }
    }

    private List<String> extractCommits(Object data) {
        if (data instanceof CveIntelligence) {
            List<String> c = ((CveIntelligence) data).getFixCommits();
            return c != null ? c : Collections.emptyList();
        }
        try {
            JsonNode node = mapper.valueToTree(data);
            JsonNode commits = node.path("fixCommits");
            List<String> result = new ArrayList<>();
            if (commits.isArray()) {
                for (JsonNode c : commits) result.add(c.asText());
            }
            return result;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private List<String> extractArticleUrls(Object data) {
        if (data instanceof CveIntelligence) {
            List<CveIntelligence.Article> articles = ((CveIntelligence) data).getArticles();
            if (articles == null) return Collections.emptyList();
            List<String> urls = new ArrayList<>();
            for (CveIntelligence.Article a : articles) {
                if (a.getUrl() != null && !a.getUrl().isEmpty()) urls.add(a.getUrl());
            }
            return urls;
        }
        try {
            JsonNode node = mapper.valueToTree(data);
            JsonNode articles = node.path("articles");
            List<String> result = new ArrayList<>();
            if (articles.isArray()) {
                for (JsonNode a : articles) {
                    String url = a.path("url").asText("");
                    if (!url.isEmpty()) result.add(url);
                }
            }
            return result;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
