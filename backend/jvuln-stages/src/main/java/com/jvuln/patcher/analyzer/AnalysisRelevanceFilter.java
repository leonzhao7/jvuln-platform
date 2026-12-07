package com.jvuln.patcher.analyzer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.store.model.CodeAnalysisResult;
import com.jvuln.patcher.strategy.LocateStrategy.PatchResult;
import com.jvuln.util.JsonPromptBatches;
import com.jvuln.util.Utf8Text;
import com.jvuln.util.ValueUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class AnalysisRelevanceFilter {

    private static final Logger log = LoggerFactory.getLogger(AnalysisRelevanceFilter.class);
    private static final int MAX_BATCH_DIFF_BYTES = 512 * 1024;

    private final LlmClient llmClient;
    private final ObjectMapper mapper;
    private final AnalysisLayerClassifier analysisLayerClassifier;
    private final PromptRegistry promptRegistry;

    public AnalysisRelevanceFilter(LlmClient llmClient, ObjectMapper mapper,
                                   AnalysisLayerClassifier analysisLayerClassifier,
                                   PromptRegistry promptRegistry) {
        this.llmClient = llmClient;
        this.mapper = mapper;
        this.analysisLayerClassifier = analysisLayerClassifier;
        this.promptRegistry = promptRegistry;
    }

    public FilterResult filterWithDecisions(String cveId, String cveDescription, String affectedComponent,
                                              Object stage2Data, List<CodeAnalysisResult> results,
                                              List<JavaFileChange> fileChanges) {
        return filterWithDecisions(cveId, cveDescription, affectedComponent, stage2Data, results,
                fileChanges, "{}");
    }

    public FilterResult filterWithDecisions(String cveId, String cveDescription, String affectedComponent,
                                              Object stage2Data, List<CodeAnalysisResult> results,
                                              List<JavaFileChange> fileChanges,
                                              String referenceAnalysis) {
        if (results == null || results.isEmpty()) {
            return new FilterResult(results, java.util.Collections.emptyList());
        }
        try {
            ObjectNode context = buildContext(cveId, cveDescription, affectedComponent, stage2Data, referenceAnalysis);
            context.put("totalFiles", results.size());
            List<String> prompts = JsonPromptBatches.partitionByTextBytes(context, "files",
                    buildFiles(results, fileChanges), "diff", MAX_BATCH_DIFF_BYTES);
            Map<String, Decision> decisions = reviewBatches(prompts, results);
            List<FileDecision> fileDecisions = buildFileDecisions(results, decisions);
            List<CodeAnalysisResult> filtered = applyDecisions(results, decisions);
            return new FilterResult(filtered, fileDecisions);
        } catch (Exception e) {
            ValueUtils.rethrowIfInterrupted(e, "Patch relevance review cancelled");
            log.warn("Analysis relevance filter failed, keeping traditional results: {}", e.getMessage());
            return new FilterResult(results, java.util.Collections.emptyList());
        }
    }

    private Map<String, Decision> reviewBatches(List<String> prompts, List<CodeAnalysisResult> results) throws Exception {
        Map<String, Decision> decisions = new LinkedHashMap<>();
        Set<String> incomplete = new LinkedHashSet<>();
        Map<String, Integer> shortNames = new LinkedHashMap<>();
        for (CodeAnalysisResult result : results) shortNames.merge(shortName(result.getFileName()), 1, Integer::sum);
        String taskPrompt = promptRegistry.getPrompt("current/patch-analysis-relevance-filter");
        for (int i = 0; i < prompts.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Patch relevance review cancelled");
            String prompt = prompts.get(i);
            JsonNode files = mapper.readTree(prompt).path("files");
            int diffBytes = 0;
            for (JsonNode file : files) diffBytes += Utf8Text.bytes(file.path("diff").asText());
            log.info("Patch relevance batch {}/{}: {} complete files, {} diff bytes, {} encoded prompt bytes",
                    i + 1, prompts.size(), files.size(), diffBytes, JsonPromptBatches.encodedBytes(prompt));
            try {
                LlmResponse response = llmClient.chat(LlmRequest.reasoning(LlmPromptStage.PATCH_ANALYSIS, taskPrompt, prompt));
                Map<String, Decision> reviewed = response == null || response.getContent() == null
                        || response.getContent().trim().isEmpty() ? Collections.emptyMap() : extractDecisions(response.getContent());
                for (JsonNode file : files) {
                    String path = file.path("fileName").asText();
                    Decision decision = reviewed.get(path);
                    if (decision == null && shortNames.getOrDefault(shortName(path), 0) == 1) decision = reviewed.get(shortName(path));
                    if (decision == null) incomplete.add(path);
                    else decisions.put(path, decision);
                }
            } catch (Exception error) {
                ValueUtils.rethrowIfInterrupted(error, "Patch relevance review cancelled");
                for (JsonNode file : files) incomplete.add(file.path("fileName").asText());
                log.warn("Patch relevance batch {} failed; keeping its files: {}", i + 1, error.getMessage());
            }
        }
        for (String path : incomplete) decisions.remove(path);
        return decisions;
    }

    public List<CodeAnalysisResult> filter(String cveId, String cveDescription, String affectedComponent,
                                           Object stage2Data, List<CodeAnalysisResult> results,
                                           List<JavaFileChange> fileChanges) {
        return filterWithDecisions(cveId, cveDescription, affectedComponent, stage2Data, results, fileChanges).filtered;
    }

    private List<FileDecision> buildFileDecisions(List<CodeAnalysisResult> results, Map<String, Decision> decisions) {
        List<FileDecision> out = new ArrayList<>();
        for (CodeAnalysisResult result : results) {
            Decision decision = decisions.get(result.getFileName());
            if (decision == null) {
                decision = decisions.get(shortName(result.getFileName()));
            }
            out.add(new FileDecision(
                    result.getFileName(),
                    decision != null ? decision.relevant : true,
                    decision != null ? decision.causal : false,
                    decision != null ? decision.reason : "",
                    decision != null ? decision.layer : ""
            ));
        }
        return out;
    }

    public static class FilterResult {
        public final List<CodeAnalysisResult> filtered;
        public final List<FileDecision> decisions;

        FilterResult(List<CodeAnalysisResult> filtered, List<FileDecision> decisions) {
            this.filtered = filtered;
            this.decisions = decisions;
        }
    }

    public static class FileDecision {
        private final String fileName;
        private final boolean relevant;
        private final boolean causal;
        private final String reason;
        private final String layer;

        public FileDecision(String fileName, boolean relevant, boolean causal, String reason, String layer) {
            this.fileName = fileName;
            this.relevant = relevant;
            this.causal = causal;
            this.reason = reason;
            this.layer = layer;
        }

        public String getFileName() { return fileName; }
        public boolean isRelevant() { return relevant; }
        public boolean isCausal() { return causal; }
        public String getReason() { return reason; }
        public String getLayer() { return layer; }
    }

    private ObjectNode buildContext(String cveId, String cveDescription, String affectedComponent,
                                   Object stage2Data, String referenceAnalysis) {
        ObjectNode root = mapper.createObjectNode();
        root.put("cveId", cveId);
        if (cveDescription != null && !cveDescription.trim().isEmpty()) {
            root.put("description", Utf8Text.cap(cveDescription, 4096));
        }
        if (affectedComponent != null && !affectedComponent.trim().isEmpty()) {
            root.put("affectedComponent", Utf8Text.cap(affectedComponent, 1024));
        }
        // PatchResult contains archive byte arrays; only its small strategy metadata belongs in a prompt.
        if (stage2Data instanceof PatchResult) root.put("patchStrategy", ((PatchResult) stage2Data).getStrategyName());
        else {
            JsonNode stage2 = mapper.valueToTree(stage2Data);
            root.put("patchStrategy", Utf8Text.cap(stage2 == null ? "" : stage2.path("strategy").asText(""), 256));
        }
        String references = referenceAnalysis == null ? "{}" : referenceAnalysis;
        if (Utf8Text.bytes(references) > 8192) {
            root.put("referenceAnalysis", Utf8Text.cap(references, 8192));
            root.put("referenceAnalysisTruncated", true);
            return root;
        }
        try {
            root.set("referenceAnalysis", mapper.readTree(references));
        } catch (Exception e) {
            root.put("referenceAnalysis", references);
        }
        return root;
    }

    private List<ObjectNode> buildFiles(List<CodeAnalysisResult> results, List<JavaFileChange> fileChanges) {
        Map<String, String> diffByFile = new LinkedHashMap<>();
        if (fileChanges != null) {
            for (JavaFileChange change : fileChanges) {
                if (change.filePath != null && change.rawSection != null) {
                    diffByFile.put(change.filePath, change.rawSection);
                }
            }
        }
        List<ObjectNode> files = new ArrayList<>();
        for (CodeAnalysisResult result : results) {
            ObjectNode file = mapper.createObjectNode();
            file.put("fileName", result.getFileName());
            file.put("changeType", defaultText(result.getChangeType(), "modified"));
            List<CodeAnalysisResult.MethodAnalysis> methods = result.getMethods() == null ? Collections.emptyList() : result.getMethods();
            file.put("methodCount", methods.size());
            file.put("callCount", result.getCallChain() == null ? 0 : result.getCallChain().size());
            ArrayNode cweMatches = mapper.createArrayNode();
            if (result.getCweMatches() != null) {
                for (CodeAnalysisResult.CweMatch match : result.getCweMatches()) {
                    if (cweMatches.size() >= 24) break;
                    ObjectNode cwe = mapper.createObjectNode();
                    cwe.put("cweId", match.getCweId());
                    cwe.put("pattern", abbreviate(match.getMatchedPattern(), 80));
                    cwe.put("matchedCode", abbreviate(match.getMatchedCode(), 180));
                    cweMatches.add(cwe);
                }
            }
            file.set("cweMatches", cweMatches);
            file.put("diff", ValueUtils.text(diffByFile.get(result.getFileName())));
            ArrayNode identities = file.putArray("methods");
            for (CodeAnalysisResult.MethodAnalysis method : methods) {
                ObjectNode identity = identities.addObject();
                identity.put("methodId", method.getMethodId());
                identity.put("methodName", method.getMethodName());
                identity.put("className", method.getClassName());
                identity.put("signature", Utf8Text.cap(method.getSignature(), 512));
            }
            files.add(file);
        }
        return files;
    }

    private List<CodeAnalysisResult> applyDecisions(List<CodeAnalysisResult> results, Map<String, Decision> decisions) {
        if (decisions.isEmpty()) {
            return results;
        }

        List<CodeAnalysisResult> filtered = new ArrayList<>();
        for (CodeAnalysisResult result : results) {
            Decision decision = decisions.get(result.getFileName());
            if (decision == null) {
                decision = decisions.get(shortName(result.getFileName()));
            }
            if (decision == null) {
                filtered.add(result);
                continue;
            }
            if (!decision.relevant) {
                continue;
            }
            List<CodeAnalysisResult.MethodAnalysis> methods = result.getMethods();
            if (decision.keepMethods != null) {
                methods = filterMethods(methods, decision.keepMethods);
            }
            filtered.add(new CodeAnalysisResult(
                    result.getFileName(),
                    result.getChangeType(),
                    decision.reason,
                    analysisLayerClassifier.mergeLayer(decision.layer, result, decision.reason),
                    methods,
                    result.getCweMatches(),
                    filterCallChain(result.getCallChain(), decision.keepMethods)));
        }

        if (filtered.isEmpty()) {
            log.info("Analysis relevance filter judged all files irrelevant");
        }
        return filtered;
    }

    private Map<String, Decision> extractDecisions(String raw) throws Exception {
        String json = raw.trim();
        if (json.startsWith("```")) {
            json = json.replaceAll("(?s)^```[a-zA-Z0-9_-]*\\n?", "")
                    .replaceAll("```\\s*$", "").trim();
        }
        int startObj = json.indexOf('{');
        int endObj = json.lastIndexOf('}');
        if (startObj >= 0 && endObj >= startObj) {
            json = json.substring(startObj, endObj + 1);
        }
        JsonNode root = mapper.readTree(json);
        JsonNode files = root.path("files");
        Map<String, Decision> out = new LinkedHashMap<>();
        if (!files.isArray()) {
            return out;
        }
        for (JsonNode node : files) {
            String fileName = node.path("fileName").asText("").trim();
            if (fileName.isEmpty()) {
                continue;
            }
            Decision decision = new Decision();
            decision.relevant = node.path("relevant").asBoolean(false);
            decision.causal = node.path("causal").asBoolean(false);
            decision.layer = node.path("layer").asText("").trim();
            decision.reason = node.path("reason").asText("").trim();
            if (node.has("keepMethods") && node.path("keepMethods").isArray()) {
                decision.keepMethods = new LinkedHashSet<>();
                for (JsonNode method : node.path("keepMethods")) {
                    String name = method.asText("").trim();
                    if (!name.isEmpty()) {
                        decision.keepMethods.add(name);
                    }
                }
            }
            out.put(fileName, decision);
        }
        return out;
    }

    private List<CodeAnalysisResult.MethodAnalysis> filterMethods(List<CodeAnalysisResult.MethodAnalysis> methods,
                                                                  Set<String> keepMethods) {
        if (methods == null) {
            return null;
        }
        if (keepMethods == null) {
            return methods;
        }
        List<CodeAnalysisResult.MethodAnalysis> out = new ArrayList<>();
        for (CodeAnalysisResult.MethodAnalysis method : methods) {
            if (keepMethods.contains(method.getMethodName()) || keepMethods.contains(method.getMethodId())) {
                out.add(method);
            }
        }
        return out;
    }

    private List<String> filterCallChain(List<String> callChain, Set<String> keepMethods) {
        if (callChain == null || keepMethods == null) {
            return callChain;
        }
        List<String> out = new ArrayList<>();
        for (String item : callChain) {
            if (item == null || item.trim().isEmpty()) {
                continue;
            }
            String lower = item.toLowerCase(Locale.ROOT);
            for (String method : keepMethods) {
                if (lower.contains(method.toLowerCase(Locale.ROOT))) {
                    out.add(item);
                    break;
                }
            }
        }
        return out;
    }

    private String joinVulnerableCode(List<CodeAnalysisResult.MethodAnalysis> methods) {
        if (methods == null || methods.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (CodeAnalysisResult.MethodAnalysis method : methods) {
            if (method.getVulnerableCode() == null || method.getVulnerableCode().trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(method.getMethodName()).append(": ").append(method.getVulnerableCode().trim());
        }
        return sb.toString();
    }

    private String joinFixedCode(List<CodeAnalysisResult.MethodAnalysis> methods) {
        if (methods == null || methods.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (CodeAnalysisResult.MethodAnalysis method : methods) {
            if (method.getFixedCode() == null || method.getFixedCode().trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append(method.getMethodName()).append(": ").append(method.getFixedCode().trim());
        }
        return sb.toString();
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        String normalized = text.trim().replace("\r", "");
        if (normalized.length() <= max) {
            return normalized;
        }
        return normalized.substring(0, max) + "...";
    }

    private String defaultText(String text, String fallback) {
        return text == null || text.trim().isEmpty() ? fallback : text;
    }

    private String shortName(String fileName) {
        if (fileName == null) {
            return "";
        }
        int idx = fileName.lastIndexOf('/');
        return idx >= 0 ? fileName.substring(idx + 1) : fileName;
    }

    private static class Decision {
        boolean relevant;
        boolean causal;
        String layer;
        String reason;
        Set<String> keepMethods;
    }
}
