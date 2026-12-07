package com.jvuln.patcher.analyzer;

import com.github.javaparser.ast.body.CallableDeclaration;
import java.util.*;

/** A version-specific static call graph; unresolved and dynamic behavior remains explicit evidence gaps. */
public final class SourceCallGraph {
    public final String revision;
    public final Map<String, Method> methods = new LinkedHashMap<>();
    public final Map<String, List<Method>> files = new LinkedHashMap<>();
    public final List<Edge> edges = new ArrayList<>();
    public final List<String> gaps = new ArrayList<>();
    public final Set<String> parsedFiles = new LinkedHashSet<>();
    public final Map<String, String> parseFailures = new LinkedHashMap<>();
    public final Map<String, String> sourceHashes = new LinkedHashMap<>();

    SourceCallGraph(String revision) { this.revision = revision; }

    public Map<String, Object> full() { return view(methods.keySet(), edges, false, Collections.emptySet()); }

    public Map<String, Object> related(Set<String> seeds, int depth, int maxNodes, int maxEdges) {
        Set<String> selected = new LinkedHashSet<>();
        for (String seed : seeds) if (methods.containsKey(seed) && selected.size() < maxNodes) selected.add(seed);
        boolean limited = seeds.size() > maxNodes;
        for (boolean incoming : new boolean[]{true, false}) {
            Set<String> frontier = new LinkedHashSet<>(seeds);
            Set<String> visited = new LinkedHashSet<>(seeds);
            for (int level = 0; level < depth && !frontier.isEmpty(); level++) {
                Set<String> next = new LinkedHashSet<>();
                for (Edge edge : edges) {
                    String anchor = incoming ? edge.callee : edge.caller;
                    String neighbor = incoming ? edge.caller : edge.callee;
                    if (neighbor == null || !frontier.contains(anchor) || visited.contains(neighbor)) continue;
                    if (selected.size() >= maxNodes) { limited = true; continue; }
                    visited.add(neighbor);
                    selected.add(neighbor);
                    if (methods.containsKey(neighbor)) next.add(neighbor);
                }
                frontier = next;
                if (level == depth - 1 && !next.isEmpty()) limited = true;
            }
        }
        List<Edge> related = new ArrayList<>();
        for (Edge edge : edges) {
            if (selected.contains(edge.caller) && (edge.callee == null || selected.contains(edge.callee))) {
                if (related.size() < maxEdges) related.add(edge); else limited = true;
            }
        }
        Map<String, Object> out = view(selected, related, limited, seeds);
        out.put("maxDepth", depth);
        out.put("direction", "callers_and_callees");
        return out;
    }

    public List<String> directCalls(String methodId) {
        LinkedHashSet<String> calls = new LinkedHashSet<>();
        for (Edge edge : edges) if (edge.caller.equals(methodId) && edge.callee != null) calls.add(edge.callee);
        return new ArrayList<>(calls);
    }

    private Map<String, Object> view(Set<String> selected, List<Edge> selectedEdges, boolean limited, Set<String> seeds) {
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (String id : selected) {
            Method method = methods.get(id);
            if (method != null) nodes.add(method.toMap());
            else {
                Map<String, Object> external = new LinkedHashMap<>();
                external.put("id", id); external.put("external", true); nodes.add(external);
            }
        }
        List<Map<String, Object>> calls = new ArrayList<>();
        int unresolved = 0;
        for (Edge edge : selectedEdges) { calls.add(edge.toMap()); if (edge.callee == null) unresolved++; }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("revision", revision);
        out.put("status", gaps.isEmpty() && unresolved == 0 && !limited ? "resolved_static" : "partial");
        out.put("semantics", "Declared static targets only; virtual dispatch, reflection, proxies and configuration require runtime evidence.");
        out.put("scope", "Production Java source methods and constructors; test sources are retained but excluded from the call graph.");
        out.put("seeds", new ArrayList<>(seeds));
        out.put("nodes", nodes);
        out.put("edges", calls);
        out.put("truncated", limited);
        out.put("unresolvedCalls", unresolved);
        out.put("totalMethods", methods.size());
        out.put("totalCalls", edges.size());
        out.put("gapCount", gaps.size());
        out.put("gaps", new ArrayList<>(gaps.subList(0, Math.min(gaps.size(), seeds.isEmpty() ? gaps.size() : 30))));
        return out;
    }

    public static final class Method {
        public final String id, name, className, file, signature, code;
        public final int startLine, endLine;
        public final boolean symbolResolved;
        final CallableDeclaration<?> declaration;
        Method(String id, String name, String className, String file, String signature, String code,
               int start, int end, boolean resolved, CallableDeclaration<?> declaration) {
            this.id = id; this.name = name; this.className = className; this.file = file;
            this.signature = signature; this.code = code; this.startLine = start; this.endLine = end;
            this.symbolResolved = resolved; this.declaration = declaration;
        }
        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id); out.put("className", className); out.put("methodName", name);
            out.put("file", file); out.put("signature", signature);
            out.put("startLine", startLine); out.put("endLine", endLine); out.put("symbolResolved", symbolResolved);
            return out;
        }
        public boolean overlaps(Set<Integer> lines) {
            for (Integer line : lines) if (line >= startLine && line <= endLine) return true;
            return false;
        }
    }

    public static final class Edge {
        public final String caller, callee, expression, file, kind, reason;
        public final int line;
        Edge(String caller, String callee, String expression, String file, int line, String kind, String reason) {
            this.caller = caller; this.callee = callee; this.expression = expression; this.file = file;
            this.line = line; this.kind = kind; this.reason = reason;
        }
        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("caller", caller); out.put("callee", callee); out.put("expression", expression);
            out.put("file", file); out.put("line", line); out.put("kind", kind);
            out.put("resolution", callee == null ? "unresolved" : "resolved_declared_target");
            if (reason != null) out.put("reason", reason);
            return out;
        }
    }
}
