package com.jvuln.patcher.analyzer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

class JavaSourceIndexerTest {
    @TempDir Path source;

    @Test void resolvesCrossClassCallsAndOverloadsWithoutInventingEdgesFromDeclarations() throws Exception {
        write("p/A.java", "package p; public class A { public void empty() {} public void trigger() { new B().sink(\"payload\"); } }");
        write("p/B.java", "package p; public class B { public void sink(String input) {} public void sink(int input) {} }");
        SourceCallGraph graph = index();
        assertTrue(graph.methods.containsKey("p.B.sink(java.lang.String)"));
        assertTrue(graph.methods.containsKey("p.B.sink(int)"));
        assertTrue(graph.edges.stream().anyMatch(e -> e.caller.equals("p.A.trigger()") && "p.B.sink(java.lang.String)".equals(e.callee)));
        assertFalse(graph.edges.stream().anyMatch(e -> e.caller.equals("p.A.empty()")));
        assertFalse(graph.edges.stream().anyMatch(e -> e.caller.equals("p.A.trigger()") && "p.B.sink(int)".equals(e.callee)));
    }

    @Test void keepsUnresolvedCallsExplicitInsteadOfConnectingByName() throws Exception {
        write("p/A.java", "package p; public class A { void trigger(Missing service) { service.sink(\"x\"); } }");
        write("p/B.java", "package p; public class B { public void sink(String input) {} }");
        SourceCallGraph graph = index();
        assertTrue(graph.edges.stream().anyMatch(e -> e.callee == null && e.expression.contains("service.sink")));
        assertFalse(graph.edges.stream().anyMatch(e -> "p.B.sink(java.lang.String)".equals(e.callee)));
        assertEquals("partial", new ObjectMapper().valueToTree(graph.full()).path("status").asText());
    }

    @Test void tracksUnchangedCallersAndTerminatesOnRecursiveGraphs() throws Exception {
        write("p/A.java", "package p; public class A { public void entry() { changed(); } void changed() { helper(); } void helper() { changed(); } }");
        SourceCallGraph graph = index();
        JsonNode related = new ObjectMapper().valueToTree(graph.related(Collections.singleton("p.A.changed()"), 6, 20, 20));
        assertTrue(related.path("nodes").toString().contains("p.A.entry()"));
        assertTrue(related.path("nodes").toString().contains("p.A.helper()"));
        assertEquals(3, related.path("edges").size());
        assertFalse(related.path("truncated").asBoolean());
    }

    @Test void attributesAnonymousMethodCallsToTheirOwnMethod() throws Exception {
        write("p/A.java", "package p; public class A { public void outer() { Runnable task = new Runnable() { public void run() { System.out.println(\"x\"); } }; } }");
        SourceCallGraph graph = index();
        assertFalse(graph.edges.stream().anyMatch(e -> "p.A.outer()".equals(e.caller) && e.expression.startsWith("System.out.println")));
        assertTrue(graph.edges.stream().anyMatch(e -> !"p.A.outer()".equals(e.caller) && e.expression.startsWith("System.out.println")));
    }

    @Test void resolvesLegacyYieldCallsAlongsideModernJavaSources() throws Exception {
        write("groovy/xml/MarkupBuilder.java", "package groovy.xml; public class MarkupBuilder {\n"
                + " public void emit() { yield(\"payload\", true); }\n"
                + " public void yield(String value, boolean escaping) { sink(value); }\n"
                + " private void sink(String value) {}\n} ");
        write("p/Entry.java", "package p; class Entry { void trigger(groovy.xml.MarkupBuilder builder) { builder.emit(); } }");
        write("p/Modern.java", "package p; public class Modern {\n"
                + " public int select(int input) { return switch (input) { case 0 -> { yield value(); } default -> input; }; }\n"
                + " private int value() { return 42; }\n}");
        write("p/ModernRecord.java", "package p; public record ModernRecord(int value) {}");
        SourceCallGraph graph = index();
        assertTrue(graph.parsedFiles.contains("groovy/xml/MarkupBuilder.java"));
        assertTrue(graph.parsedFiles.contains("p/Modern.java"));
        assertTrue(graph.parsedFiles.contains("p/ModernRecord.java"));
        assertTrue(graph.edges.stream().anyMatch(e -> "groovy.xml.MarkupBuilder.emit()".equals(e.caller)
                && "groovy.xml.MarkupBuilder.yield(java.lang.String, boolean)".equals(e.callee)));
        assertTrue(graph.edges.stream().anyMatch(e -> "p.Entry.trigger(groovy.xml.MarkupBuilder)".equals(e.caller)
                && "groovy.xml.MarkupBuilder.emit()".equals(e.callee)));
        assertTrue(graph.edges.stream().anyMatch(e -> "p.Modern.select(int)".equals(e.caller) && "p.Modern.value()".equals(e.callee)));
        assertFalse(graph.gaps.stream().anyMatch(gap -> gap.startsWith("Java parse failed:")));
    }

    @Test void resolvesTargetsFromADeclaredDependencyJar() throws Exception {
        Path library = source.resolve("dependency-source/lib/Service.java");
        Files.createDirectories(library.getParent());
        Files.write(library, "package lib; public class Service { public void sink(String input) {} }".getBytes(StandardCharsets.UTF_8));
        Path classes = source.resolve("dependency-classes"); Files.createDirectories(classes);
        javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), library.toString()));
        Path jar = source.resolve("service.jar");
        try (java.util.jar.JarOutputStream zip = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new java.util.jar.JarEntry("lib/Service.class"));
            zip.write(Files.readAllBytes(classes.resolve("lib/Service.class"))); zip.closeEntry();
        }
        com.jvuln.util.FileTrees.delete(source.resolve("dependency-source"));
        write("p/A.java", "package p; import lib.Service; class A { void trigger(Service service) { service.sink(\"payload\"); } }");
        SourceCallGraph graph = new JavaSourceIndexer().index(source, "revision", Collections.singletonList(jar), Collections.emptyList());
        assertTrue(graph.edges.stream().anyMatch(e -> "lib.Service.sink(java.lang.String)".equals(e.callee)));
        assertFalse(graph.edges.stream().anyMatch(e -> e.callee == null));
    }

    private SourceCallGraph index() throws Exception {
        return new JavaSourceIndexer().index(source, "revision", Collections.emptyList(), Collections.emptyList());
    }
    private void write(String relative, String text) throws Exception {
        Path file = source.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }
}
