package com.jvuln.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.store.PocExpCredentialsService;
import com.jvuln.store.model.PocExpFinding;
import com.jvuln.store.model.PocExpSearchResult;
import com.jvuln.llm.util.HttpUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static com.jvuln.util.ValueUtils.errorMessage;
import static com.jvuln.util.ValueUtils.limit;

@Component
class TavilyPocSearcher {

    private static final int MAX_RESULTS = 5;
    private final String fallbackApiKey;
    private final PocExpCredentialsService credentialsService;
    private final WebClient client;
    private final ObjectMapper mapper;

    @Autowired
    TavilyPocSearcher(@Value("${jvuln.tavily.api-key:}") String apiKey,
                      ObjectMapper mapper, PocExpCredentialsService credentialsService) {
        this(apiKey, mapper, credentialsService, createClient());
    }

    TavilyPocSearcher(String apiKey, ObjectMapper mapper,
                      PocExpCredentialsService credentialsService, WebClient client) {
        this.fallbackApiKey = apiKey == null ? "" : apiKey.trim();
        this.credentialsService = credentialsService;
        this.mapper = mapper;
        this.client = client;
    }

    private static WebClient createClient() {
        return WebClient.builder()
                .baseUrl("https://api.tavily.com")
                .clientConnector(new ReactorClientHttpConnector(
                        HttpClient.create().responseTimeout(Duration.ofSeconds(35))))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(2 * 1024 * 1024))
                .defaultHeader("User-Agent", "JVuln-Platform/1.0")
                .build();
    }

    TavilyPocSearcher(String apiKey, ObjectMapper mapper) {
        this(apiKey, mapper, null);
    }

    boolean isConfigured() {
        return !apiKey().isEmpty();
    }

    PocExpSearchResult search(String cveId, Consumer<String> progress) {
        String currentApiKey = apiKey();
        if (currentApiKey.isEmpty()) {
            return PocExpSearchResult.notConfigured();
        }
        ObjectNode request = mapper.createObjectNode();
        request.put("api_key", currentApiKey);
        request.put("query", cveId + " PoC exploit EXP proof of concept reproduction GitHub");
        request.put("topic", "general");
        request.put("search_depth", "advanced");
        request.put("max_results", MAX_RESULTS);
        request.put("include_answer", false);
        request.put("include_raw_content", false);
        request.put("include_images", false);

        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<Throwable> lastError = new AtomicReference<>();
        try {
            JsonNode response = HttpUtil.executeWithRetry(
                    webClient -> webClient.post().uri("/search")
                            .contentType(MediaType.APPLICATION_JSON)
                            .bodyValue(request)
                            .retrieve().bodyToMono(JsonNode.class)
                            .timeout(Duration.ofSeconds(40))
                            .doOnSubscribe(subscription -> {
                                int attempt = attempts.incrementAndGet();
                                progress.accept(attempt == 1 ? "Tavily PoC/EXP search started"
                                        : "Tavily PoC/EXP search retry " + (attempt - 1) + "/3");
                            })
                            .doOnError(lastError::set),
                    client, "Tavily PoC/EXP search for " + cveId).block();
            return PocExpSearchResult.completed(parseResults(response), attempts.get());
        } catch (RuntimeException error) {
            if (Thread.currentThread().isInterrupted()) throw error;
            Throwable failure = lastError.get() == null ? error : lastError.get();
            String message = errorMessage(failure, 500).replace(currentApiKey, "[redacted]");
            return PocExpSearchResult.failed(attempts.get(), message);
        }
    }

    private String apiKey() {
        return credentialsService == null ? fallbackApiKey : credentialsService.getTavilyApiKey();
    }

    List<PocExpFinding> parseResults(JsonNode response) {
        JsonNode results = response == null ? null : response.path("results");
        if (results == null || !results.isArray()) {
            return Collections.emptyList();
        }
        List<PocExpFinding> findings = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        for (JsonNode result : results) {
            String url = result.path("url").asText("").trim();
            if (!isHttpUrl(url) || !seenUrls.add(url)) {
                continue;
            }
            String title = limit(result.path("title").asText(""), 300);
            String excerpt = limit(result.path("content").asText(""), 4000);
            findings.add(new PocExpFinding(title, url, "TAVILY_POC", excerpt,
                    excerpt, "DISCOVERED", "", "", "", ""));
            if (findings.size() >= MAX_RESULTS) {
                break;
            }
        }
        return Collections.unmodifiableList(findings);
    }

    private boolean isHttpUrl(String value) {
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            return uri.getHost() != null && ("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
