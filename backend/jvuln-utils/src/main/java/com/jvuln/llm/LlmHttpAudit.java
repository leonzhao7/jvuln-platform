package com.jvuln.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.entity.LlmRequestLog;
import com.jvuln.store.entity.LlmRequestLog.Outcome;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Captures one HTTP attempt, before any protocol decoding discards response bytes. */
final class LlmHttpAudit {

    static final String ATTRIBUTE = LlmHttpAudit.class.getName();
    private static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private final Instant startedAt = Instant.now();
    private final long startedNanos = System.nanoTime();
    private final String model;
    private final String endpoint;
    private final String requestBody;
    private final boolean streaming;
    private final String cveId;
    private final ObjectMapper mapper;
    private final LlmTokenUsage usage;
    private final Consumer<Supplier<LlmRequestLog>> archive;
    private final ByteArrayOutputStream responseBody = new ByteArrayOutputStream();

    private Charset charset = StandardCharsets.UTF_8;
    private Integer httpStatus;
    private String errorType;
    private boolean responseTruncated;

    LlmHttpAudit(String model, String endpoint, String requestBody, boolean streaming, String cveId,
                 ObjectMapper mapper, Consumer<Supplier<LlmRequestLog>> archive) {
        this.model = model;
        this.endpoint = endpoint;
        this.requestBody = requestBody;
        this.streaming = streaming;
        this.cveId = cveId;
        this.mapper = mapper;
        this.usage = new LlmTokenUsage(LlmEndpoint.fromPath(endpoint));
        this.archive = archive;
    }

    static Mono<ClientResponse> capture(ClientRequest request, ExchangeFunction next) {
        LlmHttpAudit audit = (LlmHttpAudit) request.attributes().get(ATTRIBUTE);
        Mono<ClientResponse> response = next.exchange(request);
        return audit == null ? response : response.map(audit::captureResponse);
    }

    Flux<String> observe(Flux<String> response) {
        return response.doOnNext(this::recordUsage).doOnError(this::recordError).doFinally(signal -> {
            long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos);
            archive.accept(() -> toLog(signal, duration));
        });
    }

    private synchronized void recordUsage(String payload) {
        if (!payload.contains("\"usage\"")) return;
        try {
            usage.update(mapper.readTree(payload));
        } catch (JsonProcessingException ignored) {
            // The protocol decoder handles invalid payloads as usual.
        }
    }

    private ClientResponse captureResponse(ClientResponse response) {
        synchronized (this) {
            httpStatus = response.rawStatusCode();
            try {
                charset = response.headers().contentType().map(MediaType::getCharset).orElse(StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                // A malformed Content-Type should not interfere with the downstream decoder.
            }
        }
        return response.mutate().body(body -> body.doOnNext(this::copy)).build();
    }

    private synchronized void copy(DataBuffer data) {
        int count = Math.min(MAX_RESPONSE_BYTES - responseBody.size(), data.readableByteCount());
        responseTruncated |= count < data.readableByteCount();
        if (count > 0) {
            byte[] bytes = new byte[count];
            data.asByteBuffer(data.readPosition(), count).get(bytes);
            responseBody.write(bytes, 0, count);
        }
    }

    private synchronized void recordError(Throwable error) {
        // Exception messages can include URLs or credentials; the type is enough for the summary.
        if (httpStatus == null || httpStatus < 400) {
            errorType = error.getClass().getSimpleName();
        }
    }

    private synchronized LlmRequestLog toLog(SignalType signal, long duration) {
        Outcome outcome;
        if (signal == SignalType.CANCEL) {
            outcome = Outcome.CANCELLED;
        } else if (signal == SignalType.ON_ERROR || httpStatus == null || httpStatus < 200 || httpStatus >= 300) {
            outcome = Outcome.FAILED;
        } else {
            outcome = Outcome.COMPLETED;
        }
        String raw = httpStatus == null ? null : new String(responseBody.toByteArray(), charset);
        return new LlmRequestLog(startedAt, duration, cveId, model, endpoint, streaming, httpStatus, outcome, errorType,
                requestBody, raw, responseTruncated, usage.requestTokens(), usage.responseTokens(), usage.cachedTokens());
    }
}
