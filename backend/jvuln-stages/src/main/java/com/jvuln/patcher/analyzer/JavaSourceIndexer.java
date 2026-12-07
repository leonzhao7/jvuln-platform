package com.jvuln.patcher.analyzer;

import com.github.javaparser.*;
import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.resolution.cache.Cache;
import com.github.javaparser.printer.configuration.PrettyPrinterConfiguration;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.cache.InMemoryCache;
import com.github.javaparser.symbolsolver.resolution.typesolvers.*;
import com.jvuln.util.ValueUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public final class JavaSourceIndexer {
    public SourceCallGraph index(Path root, String revision, List<Path> dependencies, List<String> dependencyGaps) throws Exception {
        SourceCallGraph graph = new SourceCallGraph(revision);
        graph.gaps.addAll(dependencyGaps);
        ParserConfiguration config = new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE);
        JavaParser parser = new JavaParser(config);
        JavaParser legacyParser = new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8));
        Cache<Path, Optional<CompilationUnit>> parsedFiles = InMemoryCache.create();
        Map<Path, CompilationUnit> units = new LinkedHashMap<>();
        PrettyPrinterConfiguration codeOnly = new PrettyPrinterConfiguration().setPrintComments(false).setPrintJavadoc(false);
        Set<Path> roots = new LinkedHashSet<>();
        try (Stream<Path> files = Files.walk(root)) {
            Iterator<Path> sources = files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".java")).sorted().iterator();
            while (sources.hasNext()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Source indexing cancelled");
                Path file = sources.next();
                String relative = root.relativize(file).toString().replace('\\', '/');
                if (!com.jvuln.util.JavaSourceFiles.isProductionPath(relative)) continue;
                ParseResult<CompilationUnit> parsed = parser.parse(file);
                // Older sources may call methods named yield or use identifiers reserved by newer Java versions.
                if (!parsed.isSuccessful()) {
                    ParseResult<CompilationUnit> legacy = legacyParser.parse(file);
                    if (legacy.isSuccessful()) parsed = legacy;
                }
                parsedFiles.put(file.toAbsolutePath(), parsed.isSuccessful() ? parsed.getResult() : Optional.empty());
                if (!parsed.isSuccessful() || !parsed.getResult().isPresent()) {
                    String problem = ValueUtils.limit(parsed.getProblems().toString(), 300);
                    graph.parseFailures.put(relative, problem);
                    graph.gaps.add("Java parse failed: " + relative + " " + problem);
                    continue;
                }
                CompilationUnit unit = parsed.getResult().get();
                units.put(file, unit);
                graph.parsedFiles.add(relative);
                graph.sourceHashes.put(relative, com.jvuln.util.ContentHash.sha256(unit.toString(codeOnly)));
                sourceRoot(file, unit).ifPresent(roots::add);
                for (FieldDeclaration field : unit.findAll(FieldDeclaration.class)) {
                    if (!field.findAll(MethodCallExpr.class).isEmpty() || !field.findAll(ObjectCreationExpr.class).isEmpty()) {
                        graph.gaps.add("Field initializer calls are outside method-call traversal: " + relative + ":" + field.getBegin().map(p -> p.line).orElse(0));
                    }
                }
                if (!unit.findAll(InitializerDeclaration.class).isEmpty()) {
                    graph.gaps.add("Initializer blocks require additional control-flow/runtime evidence: " + relative);
                }
            }
        }
        if (units.isEmpty()) throw new java.io.IOException("No complete production Java files could be parsed in " + revision);
        CombinedTypeSolver types = new CombinedTypeSolver(new ReflectionTypeSolver(true));
        // Reuse complete ASTs so symbol resolution uses each file's successful language level too.
        for (Path sourceRoot : roots) types.add(new JavaParserTypeSolver(sourceRoot, parser, parsedFiles,
                InMemoryCache.create(), InMemoryCache.create()));
        for (Path jar : dependencies) {
            try { types.add(new JarTypeSolver(jar)); }
            catch (Exception error) { graph.gaps.add("Dependency JAR could not be indexed: " + jar.getFileName()); }
        }
        JavaSymbolSolver symbols = new JavaSymbolSolver(types);
        config.setSymbolResolver(symbols);
        for (CompilationUnit unit : units.values()) unit.setData(Node.SYMBOL_RESOLVER_KEY, symbols);
        for (Map.Entry<Path, CompilationUnit> entry : units.entrySet()) {
            String file = root.relativize(entry.getKey()).toString().replace('\\', '/');
            for (MethodDeclaration method : entry.getValue().findAll(MethodDeclaration.class)) addMethod(graph, file, method);
            for (ConstructorDeclaration constructor : entry.getValue().findAll(ConstructorDeclaration.class)) addMethod(graph, file, constructor);
        }
        for (SourceCallGraph.Method method : graph.methods.values()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Call graph construction cancelled");
            for (MethodCallExpr call : method.declaration.findAll(MethodCallExpr.class)) addCall(graph, method, call, "method_call");
            for (ObjectCreationExpr call : method.declaration.findAll(ObjectCreationExpr.class)) addCall(graph, method, call, "constructor_call");
            for (ExplicitConstructorInvocationStmt call : method.declaration.findAll(ExplicitConstructorInvocationStmt.class)) addCall(graph, method, call, "constructor_invocation");
            for (MethodReferenceExpr call : method.declaration.findAll(MethodReferenceExpr.class)) addCall(graph, method, call, "method_reference");
        }
        return graph;
    }

    private Optional<Path> sourceRoot(Path file, CompilationUnit unit) {
        Path root = file.getParent();
        String pkg = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
        if (pkg.isEmpty()) return Optional.of(root);
        String[] segments = pkg.split("\\.");
        for (int i = segments.length - 1; i >= 0; i--) {
            if (root == null || !root.getFileName().toString().equals(segments[i])) return Optional.empty();
            root = root.getParent();
        }
        return Optional.ofNullable(root);
    }

    private void addMethod(SourceCallGraph graph, String file, CallableDeclaration<?> declaration) {
        int start = declaration.getBegin().map(p -> p.line).orElse(0);
        int end = declaration.getEnd().map(p -> p.line).orElse(start);
        String className = owner(declaration);
        String signature = declaration.getSignature().asString();
        String id;
        boolean resolved = true;
        try {
            id = declaration instanceof MethodDeclaration ? ((MethodDeclaration) declaration).resolve().getQualifiedSignature()
                    : ((ConstructorDeclaration) declaration).resolve().getQualifiedSignature();
            className = declaration instanceof MethodDeclaration ? ((MethodDeclaration) declaration).resolve().declaringType().getQualifiedName()
                    : ((ConstructorDeclaration) declaration).resolve().declaringType().getQualifiedName();
        } catch (Exception error) {
            resolved = false;
            id = "unresolved-declaration:" + file + ":" + start + ":" + signature;
            graph.gaps.add("Declaration symbol unresolved: " + className + "." + signature);
        }
        if (graph.methods.containsKey(id)) {
            graph.gaps.add("Duplicate declaration across source roots: " + id);
            id = "duplicate-declaration:" + file + ":" + start + ":" + signature;
            resolved = false;
        }
        SourceCallGraph.Method method = new SourceCallGraph.Method(id, declaration.getNameAsString(), className,
                file, declaration.getDeclarationAsString(), declaration.toString(), start, end, resolved, declaration);
        graph.methods.put(id, method);
        graph.files.computeIfAbsent(file, ignored -> new ArrayList<>()).add(method);
    }

    private void addCall(SourceCallGraph graph, SourceCallGraph.Method method, Node call, String kind) {
        // Calls inside a nested/anonymous method belong to that method, not to its enclosing method.
        Node owner = call.getParentNode().orElse(null);
        while (owner != null && !(owner instanceof CallableDeclaration)) owner = owner.getParentNode().orElse(null);
        if (owner != method.declaration) return;
        String callee = null, reason = null;
        try {
            if (call instanceof MethodCallExpr) callee = ((MethodCallExpr) call).resolve().getQualifiedSignature();
            else if (call instanceof ObjectCreationExpr) callee = ((ObjectCreationExpr) call).resolve().getQualifiedSignature();
            else if (call instanceof ExplicitConstructorInvocationStmt) callee = ((ExplicitConstructorInvocationStmt) call).resolve().getQualifiedSignature();
            else callee = ((MethodReferenceExpr) call).resolve().getQualifiedSignature();
        } catch (Exception error) { reason = ValueUtils.errorMessage(error, 300); }
        graph.edges.add(new SourceCallGraph.Edge(method.id, callee, ValueUtils.limit(call.toString(), 500), method.file,
                call.getBegin().map(p -> p.line).orElse(0), kind, reason));
    }

    private String owner(CallableDeclaration<?> declaration) {
        Deque<String> names = new ArrayDeque<>();
        Node current = declaration.getParentNode().orElse(null);
        while (current != null && !(current instanceof CompilationUnit)) {
            if (current instanceof TypeDeclaration) names.addFirst(((TypeDeclaration<?>) current).getNameAsString());
            current = current.getParentNode().orElse(null);
        }
        String pkg = current instanceof CompilationUnit
                ? ((CompilationUnit) current).getPackageDeclaration().map(p -> p.getNameAsString() + ".").orElse("") : "";
        return pkg + String.join(".", names);
    }
}
