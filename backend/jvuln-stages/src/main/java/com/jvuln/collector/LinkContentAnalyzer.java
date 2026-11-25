package com.jvuln.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.store.model.CveIntelligence;
import com.jvuln.store.model.EvidenceResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.jvuln.util.ValueUtils.limit;

/** Summarizes source-level clues from classified non-advisory references. */
@Component
public class LinkContentAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(LinkContentAnalyzer.class);
    private final LlmClient llmClient;
    private final PromptRegistry promptRegistry;
    private final ObjectMapper mapper;

    public LinkContentAnalyzer(LlmClient llmClient, PromptRegistry promptRegistry,
                               ObjectMapper mapper) {
        this.llmClient = llmClient;
        this.promptRegistry = promptRegistry;
        this.mapper = mapper;
    }

    public CveIntelligence.ReferenceAnalysis analyze(String cveId, String description,
                                                      List<CveIntelligence.Article> articles,
                                                      List<EvidenceResult> linkContents) {
        if (linkContents == null || linkContents.isEmpty()) {
            return CveIntelligence.ReferenceAnalysis.empty();
        }
        try {
            String prompt = buildPrompt(cveId, description, articles, linkContents);
            LlmResponse response = llmClient.chat(LlmRequest.reasoning(
                    LlmPromptStage.INTELLIGENCE,
                    promptRegistry.getPrompt("current/intelligence-link-analysis"), prompt));
            return parse(response == null ? null : response.getContent());
        } catch (Exception e) {
            log.warn("Reference code analysis failed; continuing with empty clues: {}", e.getMessage());
            return CveIntelligence.ReferenceAnalysis.empty();
        }
    }

    private String buildPrompt(String cveId, String description,
                               List<CveIntelligence.Article> articles,
                               List<EvidenceResult> linkContents) throws Exception {
        ObjectNode root = mapper.createObjectNode();
        root.put("cveId", limit(cveId, 64));
        root.put("description", limit(description, 3000));
        Map<String, CveIntelligence.Article> byUrl = new HashMap<>();
        if (articles != null) {
            for (CveIntelligence.Article article : articles) {
                if (article != null && article.getUrl() != null) {
                    byUrl.put(article.getUrl(), article);
                }
            }
        }
        ArrayNode references = root.putArray("references");
        if (linkContents != null) {
            for (EvidenceResult content : linkContents) {
                if (content == null || !isRelevant(content.getUrl(), byUrl)) continue;
                ObjectNode item = references.addObject();
                CveIntelligence.Article article = byUrl.get(content.getUrl());
                item.put("url", limit(content.getUrl(), 512));
                item.put("category", article == null ? "" : limit(article.getCategory(), 32));
                item.put("title", limit(content.getTitle(), 300));
                item.put("status", content.getFetchStatus() == null
                        ? "" : content.getFetchStatus().name());
                item.put("content", limit(content.getExcerpt(), 12000));
                item.put("error", limit(content.getErrorMessage(), 300));
            }
        }
        return mapper.writeValueAsString(root);
    }

    private boolean isRelevant(String url, Map<String, CveIntelligence.Article> byUrl) {
        CveIntelligence.Article article = byUrl.get(url);
        if (article == null) return false;
        String category = article.getCategory();
        return category != null && !"advisory".equals(category) && !"other".equals(category);
    }

    private CveIntelligence.ReferenceAnalysis parse(String content) throws Exception {
        if (content == null || content.trim().isEmpty()) {
            return CveIntelligence.ReferenceAnalysis.empty();
        }
        JsonNode root = mapper.readTree(stripFence(content));
        if (root == null || !root.isObject()) return CveIntelligence.ReferenceAnalysis.empty();
        return new CveIntelligence.ReferenceAnalysis(
                strings(root.path("affectedClasses")),
                strings(root.path("affectedFiles")),
                limit(root.path("exploitIdea").asText(""), 4000),
                strings(root.path("exploitSteps")));
    }

    private List<String> strings(JsonNode value) {
        if (value == null || !value.isArray()) return Collections.emptyList();
        java.util.ArrayList<String> result = new java.util.ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : value) {
            String text = limit(item.asText(""), 500).trim();
            if (!text.isEmpty() && seen.add(text)) result.add(text);
            if (result.size() == 100) break;
        }
        return result;
    }

    private String stripFence(String raw) {
        String value = raw.trim();
        if (!value.startsWith("```")) return value;
        int newline = value.indexOf('\n');
        if (newline < 0) return value;
        value = value.substring(newline + 1);
        if (value.endsWith("```")) value = value.substring(0, value.length() - 3);
        return value.trim();
    }
}
