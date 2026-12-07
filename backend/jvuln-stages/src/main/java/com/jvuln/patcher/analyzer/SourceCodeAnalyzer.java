package com.jvuln.patcher.analyzer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.patcher.source.SourceClasspathResolver;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.store.model.CodeAnalysisResult;
import com.jvuln.store.model.SourceSnapshotPair;
import com.jvuln.util.AtomicFiles;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

@Component
public class SourceCodeAnalyzer {
    private final SourceClasspathResolver classpath;
    private final ObjectMapper mapper;

    public SourceCodeAnalyzer(SourceClasspathResolver classpath, ObjectMapper mapper) {
        this.classpath = classpath;
        this.mapper = mapper;
    }

    public Analysis analyze(PipelineContext ctx, SourceSnapshotPair pair, List<JavaFileChange> candidates) throws Exception {
        ctx.reportProgress("Parsing complete before/after sources and resolving method calls");
        SourceCallGraph before = index(pair, pair.before, pair.archives.before.revision);
        SourceCallGraph after = index(pair, pair.after, pair.archives.after.revision);
        List<CodeAnalysisResult> results = new ArrayList<>();
        for (JavaFileChange change : candidates) {
            if (!com.jvuln.util.JavaSourceFiles.isProductionPath(change.filePath)) continue;
            CodeAnalysisResult result = analyzeChange(change, before, after);
            if (result != null) results.add(result);
        }
        ctx.reportProgress("Found " + results.size() + " substantive Java file changes; comment/format-only changes excluded");
        AtomicFiles.write(ctx.getWorkspacePath().resolve("patches/call-graph-before.json"), mapper.writeValueAsBytes(before.full()));
        AtomicFiles.write(ctx.getWorkspacePath().resolve("patches/call-graph-after.json"), mapper.writeValueAsBytes(after.full()));
        return new Analysis(results, before, after);
    }

    private SourceCallGraph index(SourceSnapshotPair pair, Path source, String revision) throws Exception {
        List<String> gaps = new ArrayList<>();
        List<Path> jars = classpath.resolve(pair, source, gaps);
        return new JavaSourceIndexer().index(source, revision, jars, gaps);
    }

    private CodeAnalysisResult analyzeChange(JavaFileChange change, SourceCallGraph before, SourceCallGraph after) throws IOException {
        requireParsed(change.beforePath, before);
        requireParsed(change.afterPath, after);
        if (Objects.equals(change.beforePath, change.afterPath) && before.sourceHashes.containsKey(change.beforePath)
                && Objects.equals(before.sourceHashes.get(change.beforePath), after.sourceHashes.get(change.afterPath))) return null;
        List<SourceCallGraph.Method> oldMethods = before.files.getOrDefault(change.beforePath, Collections.emptyList());
        List<SourceCallGraph.Method> newMethods = after.files.getOrDefault(change.afterPath, Collections.emptyList());
        Set<String> selected = new LinkedHashSet<>();
        for (SourceCallGraph.Method method : oldMethods) if (method.overlaps(change.beforeLines)) selected.add(method.id);
        for (SourceCallGraph.Method method : newMethods) if (method.overlaps(change.afterLines)) selected.add(method.id);
        // A class/import/field change can affect any method in the class; mark its methods as context seeds.
        if (selected.isEmpty()) {
            for (SourceCallGraph.Method method : oldMethods) selected.add(method.id);
            for (SourceCallGraph.Method method : newMethods) selected.add(method.id);
        }
        List<CodeAnalysisResult.MethodAnalysis> methods = new ArrayList<>();
        Set<String> calls = new LinkedHashSet<>();
        for (String id : selected) {
            SourceCallGraph.Method oldMethod = before.methods.get(id), newMethod = after.methods.get(id);
            SourceCallGraph.Method method = oldMethod == null ? newMethod : oldMethod;
            change.methodNames.add(method.name);
            List<String> callees = oldMethod != null ? before.directCalls(id) : after.directCalls(id);
            methods.add(new CodeAnalysisResult.MethodAnalysis(method.name, method.signature,
                    oldMethod == null ? "" : oldMethod.code, newMethod == null ? "" : newMethod.code,
                    callees, method.id, method.className));
            // The compatibility field always describes the before graph. The after graph is separate.
            if (oldMethod != null) for (String callee : callees) calls.add(id + " -> " + callee);
        }
        List<CodeAnalysisResult.CweMatch> matches = new ArrayList<>();
        for (CwePatternMatcher.MatchResult hit : CwePatternMatcher.match(change.removedCode)) {
            matches.add(new CodeAnalysisResult.CweMatch(hit.cweId, hit.cweName, hit.pattern, hit.matchedCode, hit.explanation));
        }
        return new CodeAnalysisResult(change.filePath, change.changeType, null, null, methods, matches, new ArrayList<>(calls));
    }

    private void requireParsed(String path, SourceCallGraph graph) throws IOException {
        if (!"/dev/null".equals(path) && !graph.parsedFiles.contains(path)) {
            String problem = graph.parseFailures.get(path);
            throw new IOException("Stage 2 stopped: changed source file is missing or cannot be parsed at revision "
                    + graph.revision + ": " + path + (problem == null ? "" : ". " + problem));
        }
    }

    public static final class Analysis {
        public final List<CodeAnalysisResult> results;
        public final SourceCallGraph before;
        public final SourceCallGraph after;
        Analysis(List<CodeAnalysisResult> results, SourceCallGraph before, SourceCallGraph after) {
            this.results = results; this.before = before; this.after = after;
        }
        public Map<String, Object> relatedGraphs(List<CodeAnalysisResult> relevant) {
            Set<String> seeds = new LinkedHashSet<>();
            for (CodeAnalysisResult result : relevant) for (CodeAnalysisResult.MethodAnalysis method : result.getMethods()) {
                if (method.getMethodId() != null) seeds.add(method.getMethodId());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("before", before.related(seeds, 6, 120, 300));
            out.put("after", after.related(seeds, 6, 120, 300));
            out.put("beforeGraphPath", "patches/call-graph-before.json");
            out.put("afterGraphPath", "patches/call-graph-after.json");
            return out;
        }
    }
}
