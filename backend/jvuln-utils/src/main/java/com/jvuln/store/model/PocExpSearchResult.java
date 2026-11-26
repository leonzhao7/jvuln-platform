package com.jvuln.store.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.List;

import static com.jvuln.util.ValueUtils.immutableList;
import static com.jvuln.util.ValueUtils.text;

/** PoC references and the outcome of the search that discovered them. */
public final class PocExpSearchResult {

    private final List<PocExpFinding> findings;
    private final SearchStatus searchStatus;

    public PocExpSearchResult(List<PocExpFinding> findings, SearchStatus searchStatus) {
        this.findings = immutableList(findings);
        this.searchStatus = searchStatus;
    }

    public static PocExpSearchResult completed(List<PocExpFinding> findings, int attempts) {
        return new PocExpSearchResult(findings, new SearchStatus("COMPLETED", attempts, ""));
    }

    public static PocExpSearchResult failed(int attempts, String error) {
        return new PocExpSearchResult(Collections.<PocExpFinding>emptyList(),
                new SearchStatus("FAILED", attempts, error));
    }

    public static PocExpSearchResult notConfigured() {
        return new PocExpSearchResult(Collections.<PocExpFinding>emptyList(),
                new SearchStatus("NOT_CONFIGURED", 0, ""));
    }

    public PocExpSearchResult withFindings(List<PocExpFinding> enriched) {
        return new PocExpSearchResult(enriched, searchStatus);
    }

    public List<PocExpFinding> getFindings() { return findings; }
    public SearchStatus getSearchStatus() { return searchStatus; }

    /** Persisted independently of the references, so a failed search is never an empty success. */
    public static final class SearchStatus {
        private final String status;
        private final int attempts;
        private final String errorMessage;

        @JsonCreator
        public SearchStatus(@JsonProperty("status") String status,
                            @JsonProperty("attempts") int attempts,
                            @JsonProperty("errorMessage") String errorMessage) {
            this.status = text(status);
            this.attempts = Math.max(0, attempts);
            this.errorMessage = text(errorMessage);
        }

        public String getStatus() { return status; }
        public int getAttempts() { return attempts; }
        public String getErrorMessage() { return errorMessage; }
    }
}
