package com.jvuln.store.entity;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.EnumType;
import javax.persistence.Enumerated;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.Index;
import javax.persistence.Lob;
import javax.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "llm_request_log", indexes = @Index(columnList = "started_at, id"))
public class LlmRequestLog {

    public enum Outcome { COMPLETED, FAILED, CANCELLED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(nullable = false)
    private long durationMs;

    @Column(name = "cve_id", length = 20)
    private String cveId;

    @Column(length = 512)
    private String model;

    @Column(nullable = false)
    private String endpoint;

    @Column(nullable = false)
    private boolean streaming;

    private Integer httpStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Outcome outcome;

    private String errorType;

    private Integer requestTokens;
    private Integer responseTokens;
    private Integer cachedTokens;

    @Lob
    @Column(nullable = false)
    private String requestBody;

    @Lob
    private String responseBody;

    @Column(nullable = false)
    private boolean responseTruncated;

    protected LlmRequestLog() {}

    public LlmRequestLog(Instant startedAt, long durationMs, String cveId, String model, String endpoint, boolean streaming,
                         Integer httpStatus, Outcome outcome, String errorType, String requestBody,
                         String responseBody, boolean responseTruncated, Integer requestTokens,
                         Integer responseTokens, Integer cachedTokens) {
        this.startedAt = startedAt;
        this.durationMs = durationMs;
        this.cveId = cveId;
        this.model = model;
        this.endpoint = endpoint;
        this.streaming = streaming;
        this.httpStatus = httpStatus;
        this.outcome = outcome;
        this.errorType = errorType;
        this.requestTokens = requestTokens;
        this.responseTokens = responseTokens;
        this.cachedTokens = cachedTokens;
        this.requestBody = requestBody;
        this.responseBody = responseBody;
        this.responseTruncated = responseTruncated;
    }

    public Long getId() { return id; }
    public Instant getStartedAt() { return startedAt; }
    public long getDurationMs() { return durationMs; }
    public String getCveId() { return cveId; }
    public String getModel() { return model; }
    public String getEndpoint() { return endpoint; }
    public boolean isStreaming() { return streaming; }
    public Integer getHttpStatus() { return httpStatus; }
    public Outcome getOutcome() { return outcome; }
    public String getErrorType() { return errorType; }
    public Integer getRequestTokens() { return requestTokens; }
    public Integer getResponseTokens() { return responseTokens; }
    public Integer getCachedTokens() { return cachedTokens; }
    public String getRequestBody() { return requestBody; }
    public String getResponseBody() { return responseBody; }
    public boolean isResponseTruncated() { return responseTruncated; }
}
