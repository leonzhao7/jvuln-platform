package com.jvuln.patcher.analyzer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.patcher.DiffParser;
import com.jvuln.patcher.source.SourceClasspathResolver;
import com.jvuln.patcher.strategy.MavenSourceDiffStrategy;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.model.CodeAnalysisResult;
import com.jvuln.store.model.SourceSnapshotPair;
import com.jvuln.util.SourceArchivePair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SourceCodeAnalyzerTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void mapsDiffLinesToCompleteMethodsAndKeepsVersionGraphsSeparate() throws Exception {
        PipelineContext ctx = context();
        SourceSnapshotPair pair = pair(ctx);
        String before = "package p;\npublic class A {\n public void entry() { changed(); }\n public void changed() { dangerous(); }\n public void dangerous() {}\n public void safe() {}\n}\n";
        String after = before.replace("changed() { dangerous(); }", "changed() { safe(); }");
        write(pair.before.resolve("p/A.java"), before);
        write(pair.after.resolve("p/A.java"), after);
        write(pair.before.resolve("src/test/java/p/RegressionTest.java"), "package p; class RegressionTest {}\n");
        write(pair.after.resolve("src/test/java/p/RegressionTest.java"), "deliberately unsupported test syntax\n");
        String diff = new MavenSourceDiffStrategy(HttpUtil.defaults()).diffSources(pair.before, pair.after, "vuln", "fixed");
        SourceCodeAnalyzer.Analysis analysis = analyzer().analyze(ctx, pair, DiffParser.javaChanges(diff));
        assertEquals(1, analysis.results.get(0).getMethods().size());
        assertEquals("p.A.changed()", analysis.results.get(0).getMethods().get(0).getMethodId());
        assertTrue(analysis.results.get(0).getMethods().get(0).getVulnerableCode().contains("public void changed()"));
        JsonNode graphs = mapper.valueToTree(analysis.relatedGraphs(analysis.results));
        assertTrue(graphs.path("before").path("nodes").toString().contains("p.A.entry()"));
        assertTrue(graphs.path("before").path("edges").toString().contains("p.A.dangerous()"));
        assertFalse(graphs.path("before").path("edges").toString().contains("p.A.safe()"));
        assertTrue(graphs.path("after").path("edges").toString().contains("p.A.safe()"));
        assertFalse(graphs.path("after").path("edges").toString().contains("p.A.dangerous()"));
        assertTrue(Files.isRegularFile(ctx.getWorkspacePath().resolve("patches/call-graph-before.json")));
        assertTrue(Files.isRegularFile(pair.before.resolve("p/A.java")));
        assertTrue(Files.isRegularFile(pair.after.resolve("p/A.java")));
    }

    @Test void stopsWhenAChangedCompleteFileIsMissingAndKeepsSources() throws Exception {
        PipelineContext ctx = context();
        SourceSnapshotPair pair = pair(ctx);
        write(pair.before.resolve("p/A.java"), "package p; class A { void a() {} }");
        write(pair.after.resolve("p/A.java"), "package p; class A { void a() {} }");
        String diff = "diff --git a/p/Missing.java b/p/Missing.java\n--- a/p/Missing.java\n+++ b/p/Missing.java\n@@ -1 +1 @@\n-class Missing {}\n+class Missing { int n; }\n";
        Exception failure = assertThrows(Exception.class, () -> analyzer().analyze(ctx, pair, DiffParser.javaChanges(diff)));
        assertTrue(failure.getMessage().contains("missing or cannot be parsed"));
        assertTrue(Files.exists(pair.before.resolve("p/A.java")));
        assertTrue(Files.exists(pair.after.resolve("p/A.java")));
    }

    @Test void handlesRenameCoordinatesWithoutUsingTheNewPathForOldSource() throws Exception {
        String diff = "diff --git a/p/Old.java b/p/New.java\nsimilarity index 90%\nrename from p/Old.java\nrename to p/New.java\n--- a/p/Old.java\n+++ b/p/New.java\n@@ -3,2 +3,3 @@\n keep();\n-old();\n+newCall();\n+secondCall();\n";
        JavaFileChange change = DiffParser.javaChanges(diff).get(0);
        assertEquals("p/Old.java", change.beforePath);
        assertEquals("p/New.java", change.afterPath);
        assertEquals(Collections.singleton(4), change.beforeLines);
        assertEquals(new java.util.LinkedHashSet<>(java.util.Arrays.asList(4, 5)), change.afterLines);
    }

    @Test void analyzesChangedLegacyYieldCallsFromCompleteSources() throws Exception {
        PipelineContext ctx = context();
        SourceSnapshotPair pair = pair(ctx);
        String before = "package groovy.xml;\npublic class MarkupBuilder {\n"
                + " public void emit() { yield(\"payload\", false); }\n"
                + " public void yield(String value, boolean escaping) {}\n}\n";
        write(pair.before.resolve("groovy/xml/MarkupBuilder.java"), before);
        write(pair.after.resolve("groovy/xml/MarkupBuilder.java"), before.replace("false", "true"));
        String diff = new MavenSourceDiffStrategy(HttpUtil.defaults()).diffSources(pair.before, pair.after, "2.4.3", "2.4.8");
        SourceCodeAnalyzer.Analysis analysis = analyzer().analyze(ctx, pair, DiffParser.javaChanges(diff));
        assertEquals(1, analysis.results.size());
        CodeAnalysisResult.MethodAnalysis method = analysis.results.get(0).getMethods().get(0);
        assertEquals("groovy.xml.MarkupBuilder.emit()", method.getMethodId());
        assertTrue(method.getVulnerableCode().contains("false"));
        assertTrue(method.getFixedCode().contains("true"));
        assertEquals(Collections.singletonList("groovy.xml.MarkupBuilder.yield(java.lang.String, boolean)"), method.getCalledMethods());
    }

    @Test void stopsWithParseDiagnosticsWhenChangedSourceIsMalformed() throws Exception {
        PipelineContext ctx = context();
        SourceSnapshotPair pair = pair(ctx);
        write(pair.before.resolve("p/A.java"), "package p; class A { void a() {} }");
        write(pair.after.resolve("p/A.java"), "package p; class A { void a() {} }");
        write(pair.before.resolve("p/Broken.java"), "package p; class Broken { void broken( }");
        write(pair.after.resolve("p/Broken.java"), "package p; class Broken { void broken() {} }");
        String diff = new MavenSourceDiffStrategy(HttpUtil.defaults()).diffSources(pair.before, pair.after, "before", "after");
        Exception failure = assertThrows(Exception.class, () -> analyzer().analyze(ctx, pair, DiffParser.javaChanges(diff)));
        assertTrue(failure.getMessage().contains("p/Broken.java"));
        assertTrue(failure.getMessage().contains("Parse error"));
        assertTrue(Files.exists(pair.before.resolve("p/Broken.java")));
    }

    @Test void excludesCommentAndFormattingOnlyChangesButKeepsCodeChanges() throws Exception {
        PipelineContext ctx = context();
        SourceSnapshotPair pair = pair(ctx);
        write(pair.before.resolve("p/Noise.java"), "/* Copyright 2015 */\npackage p; class Noise { /** Old docs */ void a() {} }");
        write(pair.after.resolve("p/Noise.java"), "/* Copyright 2016 */\npackage p;\nclass Noise { /** New docs */\n void a() {\n }\n}");
        write(pair.before.resolve("p/Guard.java"), "package p; class Guard { String policy = \"/* unsafe */\"; void check() {} }");
        write(pair.after.resolve("p/Guard.java"), "package p; class Guard { String policy = \"/* safe */\"; void check() {} }");
        String diff = new MavenSourceDiffStrategy(HttpUtil.defaults()).diffSources(pair.before, pair.after, "before", "after");
        SourceCodeAnalyzer.Analysis analysis = analyzer().analyze(ctx, pair, DiffParser.javaChanges(diff));
        assertEquals(1, analysis.results.size());
        assertEquals("p/Guard.java", analysis.results.get(0).getFileName());
        assertTrue(analysis.before.parsedFiles.contains("p/Noise.java"));
        assertTrue(analysis.after.methods.containsKey("p.Noise.a()"));
    }

    private SourceCodeAnalyzer analyzer() throws Exception {
        SourceClasspathResolver classpath = mock(SourceClasspathResolver.class);
        when(classpath.resolve(any(), any(), any())).thenReturn(Collections.emptyList());
        return new SourceCodeAnalyzer(classpath, mapper);
    }
    private PipelineContext context() throws Exception {
        WorkspaceManager workspace = new WorkspaceManager(directory.toString(), mapper);
        return new PipelineContext("CVE-2026-12345", workspace.initCveWorkspace("CVE-2026-12345"), null, workspace);
    }
    private SourceSnapshotPair pair(PipelineContext ctx) {
        SourceArchivePair archives = new SourceArchivePair("test", null, null,
                new SourceArchivePair.Archive("before", null, "", null, false),
                new SourceArchivePair.Archive("after", null, "", null, false));
        return new SourceSnapshotPair(ctx.getWorkspacePath().resolve("patches/source/before"),
                ctx.getWorkspacePath().resolve("patches/source/after"), archives, 1, 1);
    }
    private void write(Path path, String source) throws Exception {
        Files.createDirectories(path.getParent()); Files.write(path, source.getBytes(StandardCharsets.UTF_8));
    }
}
