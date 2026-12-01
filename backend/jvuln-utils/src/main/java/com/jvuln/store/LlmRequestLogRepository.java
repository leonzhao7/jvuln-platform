package com.jvuln.store;

import com.jvuln.store.entity.LlmRequestLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;

public interface LlmRequestLogRepository extends JpaRepository<LlmRequestLog, Long> {

    @Query(value = "select l.id as id, l.startedAt as startedAt, l.durationMs as durationMs, "
            + "l.cveId as cveId, l.model as model, l.endpoint as endpoint, l.streaming as streaming, "
            + "l.httpStatus as httpStatus, l.outcome as outcome, l.errorType as errorType, "
            + "l.requestTokens as requestTokens, l.responseTokens as responseTokens, l.cachedTokens as cachedTokens "
            + "from LlmRequestLog l order by l.startedAt desc, l.id desc",
            countQuery = "select count(l) from LlmRequestLog l")
    Page<Summary> findSummaries(Pageable pageable);

    interface Summary {
        Long getId();
        Instant getStartedAt();
        long getDurationMs();
        String getCveId();
        String getModel();
        String getEndpoint();
        boolean getStreaming();
        Integer getHttpStatus();
        LlmRequestLog.Outcome getOutcome();
        String getErrorType();
        Integer getRequestTokens();
        Integer getResponseTokens();
        Integer getCachedTokens();
    }
}
