package com.jvuln.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.util.RequestLogContext;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

abstract class AbstractLlmCaller implements LlmProtocolCaller {

    protected final ObjectMapper mapper;
    protected final String model;
    private final String endpointUri;
    private final String endpointPath;
    private final HttpUtil.Client webClient;
    private final LlmAuditLogger auditLogger;

    AbstractLlmCaller(LlmConfigProvider.ActiveConfig config, ObjectMapper mapper,
                      LlmEndpoint expectedEndpoint, boolean messagesHeaders,
                      LlmAuditLogger auditLogger, HttpUtil http) {
        if (config == null) {
            throw new IllegalArgumentException("LLM config is required");
        }
        if (mapper == null) {
            throw new IllegalArgumentException("ObjectMapper is required");
        }
        LlmEndpoint configuredEndpoint = LlmEndpoint.fromPath(config.getEndpoint());
        if (configuredEndpoint != expectedEndpoint) {
            throw new IllegalArgumentException("Expected endpoint " + expectedEndpoint.getPath()
                    + " but configured " + config.getEndpoint());
        }
        this.mapper = mapper;
        this.model = config.getModel();
        this.endpointPath = expectedEndpoint.getPath();
        this.endpointUri = expectedEndpoint.resolveUri(config.getBaseUrl());
        this.webClient = buildWebClient(http, config.getApiKey(), messagesHeaders, config.getUserAgent());
        this.auditLogger = auditLogger;
    }

    protected String postJson(ObjectNode body) {
        String requestBody = body.toString();
        String cveId = LlmConversationContext.getCveId();
        String raw;
        try {
            raw = webClient.execute(client -> post(client, requestBody, false, cveId).singleOrEmpty());
        } catch (WebClientResponseException e) {
            if (auditLogger != null) {
                auditLogger.log(model, endpointPath, body, e.getResponseBodyAsString());
            }
            throw apiException(e);
        }
        if (auditLogger != null) {
            auditLogger.log(model, endpointPath, body, raw);
        }
        return raw;
    }

    protected Flux<String> postSse(ObjectNode body) {
        String requestBody = body.toString();
        String cveId = LlmConversationContext.getCveId();
        return webClient.stream(client -> post(client, requestBody, true, cveId));
    }

    private Flux<String> post(WebClient client, String requestBody, boolean streaming, String cveId) {
        LlmHttpAudit audit = auditLogger == null ? null
                : auditLogger.beginHttpAttempt(model, endpointPath, requestBody, streaming, cveId);
        WebClient.RequestBodySpec request = client.post().uri(endpointUri).contentType(MediaType.APPLICATION_JSON);
        if (streaming) request.accept(MediaType.TEXT_EVENT_STREAM);
        if (audit != null) request.attribute(LlmHttpAudit.ATTRIBUTE, audit);
        WebClient.ResponseSpec response = request.bodyValue(requestBody).retrieve();
        Flux<String> result = streaming ? response.bodyToFlux(String.class).flatMapIterable(this::ssePayloads)
                : response.bodyToMono(String.class).flux();
        return audit == null ? result : audit.observe(result);
    }

    private List<String> ssePayloads(String chunk) {
        if (chunk == null || chunk.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String trimmed = chunk.trim();
        if (trimmed.startsWith("{")) {
            return Collections.singletonList(trimmed);
        }
        List<String> payloads = new ArrayList<>();
        String[] lines = chunk.split("\\r?\\n");
        for (String line : lines) {
            String value = line.trim();
            if (value.isEmpty() || value.startsWith("event:") || value.startsWith("id:")) {
                continue;
            }
            if (value.startsWith("data:")) {
                value = value.substring("data:".length()).trim();
            }
            if (!value.isEmpty()) {
                payloads.add(value);
            }
        }
        return payloads;
    }

    protected JsonNode parseArguments(String arguments) {
        try {
            String value = arguments == null ? "" : arguments.trim();
            return value.isEmpty() ? mapper.createObjectNode() : mapper.readTree(value);
        } catch (Exception e) {
            ObjectNode raw = mapper.createObjectNode();
            raw.put("_raw", arguments == null ? "" : arguments);
            return raw;
        }
    }

    protected RuntimeException parseException(String raw, Exception cause) {
        return new RuntimeException("Failed to parse LLM response from " + endpointPath
                + ": " + describeRaw(raw), cause);
    }

    protected RuntimeException eventException(JsonNode event) {
        String message = event.path("error").path("message").asText(null);
        if (message == null || message.isEmpty()) {
            message = event.path("message").asText("unknown streaming error");
        }
        return new RuntimeException("LLM streaming error from " + endpointPath + ": " + message);
    }

    private HttpUtil.Client buildWebClient(HttpUtil http, String apiKey, boolean messagesHeaders, String userAgent) {
        return http.llmClient(builder -> {
            builder.filter(RequestLogContext.llmRequestFilter(model, endpointPath))
                    .filter(LlmHttpAudit::capture)
                    .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(10 * 1024 * 1024));
            if (userAgent != null && !userAgent.trim().isEmpty()) {
                builder.defaultHeader("User-Agent", userAgent);
            }
            if (messagesHeaders) {
                builder.defaultHeader("anthropic-version", "2023-06-01");
            }
            if (apiKey != null && !apiKey.trim().isEmpty()) {
                builder.defaultHeader("Authorization", "Bearer " + apiKey);
                if (messagesHeaders) {
                    builder.defaultHeader("x-api-key", apiKey);
                }
            }
        });
    }

    private RuntimeException apiException(WebClientResponseException e) {
        return new RuntimeException("LLM API error " + e.getRawStatusCode() + " from "
                + endpointPath + ": " + truncate(e.getResponseBodyAsString(), 1200), e);
    }

    private String describeRaw(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "empty response";
        }
        String value = raw.trim();
        if (value.startsWith("<")) {
            return "received HTML instead of JSON: " + truncate(value, 400);
        }
        return truncate(value, 800);
    }

    protected String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) + "..." : value;
    }
}
