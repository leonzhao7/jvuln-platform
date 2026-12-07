package com.jvuln.patcher;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.patcher.analyzer.*;
import com.jvuln.patcher.source.PatchSourceResolver;
import com.jvuln.patcher.source.SourceClasspathResolver;
import com.jvuln.patcher.strategy.*;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.pipeline.model.StageResult;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.model.SourceSnapshotPair;
import com.jvuln.util.SourceArchivePair;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.llm.util.HttpUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PatchAnalysisStageSourceTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final MavenSourceDiffStrategy maven = mock(MavenSourceDiffStrategy.class);
    private final AiPatchSearchStrategy ai = mock(AiPatchSearchStrategy.class);
    private final PatchSourceResolver resolver = mock(PatchSourceResolver.class);

    @Test void aLocatedDiffCannotBypassTheSourceRequirementOrLeaveAStaleCheckpoint() throws Exception {
        PipelineContext ctx = context();
        ctx.getWorkspaceManager().writeStageData(ctx.getCveId(), 2, Collections.singletonMap("stale", true));
        LocateStrategy locator = mock(LocateStrategy.class);
        LocateStrategy.PatchResult patch = new LocateStrategy.PatchResult("commit", "sha", "fix", "diff --git a/C.java b/C.java");
        when(locator.locate(anyString(), nullable(String.class), anyList())).thenReturn(Optional.of(patch));
        when(resolver.acquire(any(), any(), any(), any())).thenThrow(new IOException("Stage 2 stopped: sources unavailable"));
        SourceCodeAnalyzer analyzer = mock(SourceCodeAnalyzer.class);
        StageResult result = stage(Collections.singletonList(locator), analyzer).execute(ctx);
        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("sources unavailable"));
        assertFalse(ctx.getWorkspaceManager().isStageComplete(ctx.getCveId(), 2));
        verifyNoInteractions(analyzer);
        assertTrue(Files.exists(ctx.getWorkspacePath().resolve("patches/source/before")));
    }

    @Test void noCommitStillRunsVersionSourceFallbackAndWritesBothGraphs() throws Exception {
        PipelineContext ctx = context();
        when(ai.locateWithAiHints(anyString(), nullable(String.class), nullable(String.class), nullable(String.class),
                nullable(String.class), nullable(String.class), nullable(String.class), anyList(), anyString())).thenReturn(Optional.empty());
        Path before = ctx.getWorkspacePath().resolve("patches/source/before"), after = ctx.getWorkspacePath().resolve("patches/source/after");
        String code = "package p; class C { void changed() { dangerous(); } void dangerous() {} void safe() {} }\n";
        Files.createDirectories(before.resolve("p")); Files.createDirectories(after.resolve("p"));
        Files.write(before.resolve("p/C.java"), code.getBytes(StandardCharsets.UTF_8));
        Files.write(after.resolve("p/C.java"), code.replace("changed() { dangerous(); }", "changed() { safe(); }").getBytes(StandardCharsets.UTF_8));
        SourceArchivePair archives = new SourceArchivePair("maven-versions", "org.demo", "demo",
                new SourceArchivePair.Archive("1.0", "1.0", "", null, false), new SourceArchivePair.Archive("1.1", "1.1", "", null, false));
        SourceSnapshotPair pair = new SourceSnapshotPair(before, after, archives, 1, 1);
        String diff = new MavenSourceDiffStrategy(HttpUtil.defaults()).diffSources(before, after, "1.0", "1.1");
        LocateStrategy.PatchResult patch = new LocateStrategy.PatchResult("versions", "1.1", "compare", diff);
        patch.setStrategyName("maven-source-fallback");
        when(resolver.acquire(any(), isNull(), any(), any())).thenReturn(new PatchSourceResolver.Resolution(patch, pair));
        SourceClasspathResolver classpath = mock(SourceClasspathResolver.class);
        when(classpath.resolve(any(), any(), any())).thenReturn(Collections.emptyList());
        StageResult result = stage(Collections.emptyList(), new SourceCodeAnalyzer(classpath, mapper)).execute(ctx);
        assertTrue(result.isSuccess(), result.getErrorMessage());
        assertEquals("1.0", mapper.valueToTree(result.getData()).path("sourceSnapshots").path("before").path("version").asText());
        assertTrue(mapper.valueToTree(result.getData()).path("callGraphs").has("before"));
        assertTrue(Files.exists(before.resolve("p/C.java")));
        assertTrue(Files.exists(after.resolve("p/C.java")));
    }

    @Test void repairsAGlobalGhsaRepositoryHintBeforeCommitSearch() throws Exception {
        PipelineContext ctx = context();
        Map<String, Object> intel = new LinkedHashMap<>();
        intel.put("sourceRepo", "https://github.com/advisories/GHSA-xphj-m9cc-8fmq");
        intel.put("fixedVersion", "2.4.8");
        Map<String, String> coordinate = new LinkedHashMap<>();
        coordinate.put("groupId", "org.codehaus.groovy"); coordinate.put("artifactId", "groovy-all");
        intel.put("artifact", coordinate);
        ctx.getCompletedStages().put(1, StageResult.success(1, "intel", intel));
        when(maven.resolveSourceRepository("org.codehaus.groovy", "groovy-all", "2.4.8"))
                .thenReturn("https://github.com/apache/groovy");
        LocateStrategy locator = mock(LocateStrategy.class);
        LocateStrategy.PatchResult patch = new LocateStrategy.PatchResult("commit", "sha", "fix", "diff");
        when(locator.locate(anyString(), nullable(String.class), anyList())).thenReturn(Optional.of(patch));
        when(resolver.acquire(any(), any(), any(), any())).thenThrow(new IOException("sources unavailable"));
        stage(Collections.singletonList(locator), mock(SourceCodeAnalyzer.class)).execute(ctx);
        verify(locator).locate(ctx.getCveId(), "https://github.com/apache/groovy", Collections.emptyList());
    }

    private PipelineContext context() throws Exception {
        WorkspaceManager workspace = new WorkspaceManager(directory.toString(), mapper);
        PipelineContext ctx = new PipelineContext("CVE-2026-12345", workspace.initCveWorkspace("CVE-2026-12345"), null, workspace);
        ctx.getCompletedStages().put(1, StageResult.success(1, "intel", Collections.singletonMap("description", "changed dangerous code")));
        return ctx;
    }
    private PatchAnalysisStage stage(List<LocateStrategy> locators, SourceCodeAnalyzer analyzer) {
        DiffRelevanceFilter prefilter = mock(DiffRelevanceFilter.class);
        when(prefilter.preFilterOnly(anyList(), nullable(String.class))).thenAnswer(call -> call.getArgument(0));
        AnalysisLayerClassifier classifier = new AnalysisLayerClassifier();
        AnalysisRelevanceFilter filter = new AnalysisRelevanceFilter(mock(LlmClient.class), mapper, classifier, new PromptRegistry());
        VulnerabilityFactResolver facts = mock(VulnerabilityFactResolver.class);
        when(facts.resolve(anyString(), any(), any(), anyList(), anyString())).thenReturn(Collections.emptyMap());
        return new PatchAnalysisStage(locators, maven, ai, prefilter, filter, classifier, facts, resolver, analyzer);
    }
}
