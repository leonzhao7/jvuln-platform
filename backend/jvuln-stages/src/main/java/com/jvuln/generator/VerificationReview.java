package com.jvuln.generator;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.jvuln.generator.ArtifactGenUtils.*;

class VerificationReview {
    final String verdict;
    final String pocStatus;
    final String reason;
    final List<String> matchedSignals;
    final List<String> missingEvidence;
    final List<String> falsePositiveRisks;
    final List<String> nextActions;

    private VerificationReview(String verdict, String pocStatus, String reason,
                               List<String> matchedSignals, List<String> missingEvidence,
                               List<String> falsePositiveRisks, List<String> nextActions) {
        String normalizedVerdict = normalizeVerdict(verdict);
        String normalizedStatus = normalizePocStatus(pocStatus, normalizedVerdict);
        this.matchedSignals = normalizeList(matchedSignals);
        this.missingEvidence = normalizeList(missingEvidence);
        this.falsePositiveRisks = normalizeList(falsePositiveRisks);
        this.nextActions = normalizeList(nextActions);
        String reviewReason = reason == null ? "" : reason.trim();
        boolean claimsVerified = "verified".equals(normalizedVerdict) || "verified".equals(normalizedStatus);
        boolean supported = "verified".equals(normalizedVerdict) && "verified".equals(normalizedStatus)
                && !reviewReason.isEmpty() && !this.matchedSignals.isEmpty()
                && this.missingEvidence.isEmpty() && this.falsePositiveRisks.isEmpty();
        if (claimsVerified && !supported) {
            normalizedVerdict = "unverified";
            normalizedStatus = "unverified";
            this.missingEvidence.add("A verified review must agree on verdict/status, cite matched execution signals, "
                    + "and leave no missing evidence or unresolved false-positive risks.");
        } else if (!"verified".equals(normalizedVerdict) && !"skipped".equals(normalizedVerdict)) {
            normalizedStatus = "unverified";
        } else if ("skipped".equals(normalizedVerdict) && !"skipped".equals(normalizedStatus)) {
            normalizedVerdict = "unverified";
            normalizedStatus = "unverified";
            this.missingEvidence.add("Reviewer verdict and PoC status disagree.");
        }
        this.verdict = normalizedVerdict;
        this.pocStatus = normalizedStatus;
        this.reason = reviewReason.isEmpty() ? "Independent review did not provide a supported verification conclusion."
                : reviewReason;
        if ("unverified".equals(this.pocStatus) && this.nextActions.isEmpty()) {
            this.nextActions.add("Address the missing evidence or false-positive risk, rerun the PoC, and request review again.");
        }
    }

    static VerificationReview fromJson(JsonNode node) {
        return new VerificationReview(
                node.path("verdict").asText("inconclusive"), node.path("pocStatus").asText(""),
                node.path("reason").asText(""), readList(node.path("matchedSignals")),
                readList(node.path("missingEvidence")), readList(node.path("falsePositiveRisks")),
                readList(node.path("nextActions")));
    }

    static VerificationReview executionFailure(ValidationResult validation) {
        List<String> gaps = new ArrayList<>();
        String action;
        if (validation == null) {
            gaps.add("No fresh backend validation is available for this attempt.");
            action = "Run full compile/startup/PoC validation before requesting verification.";
        } else if (!validation.compileOk) {
            gaps.add("The latest demo build did not succeed. " + truncate(validation.compileMessage, 600));
            action = "Fix the latest build failure, then rerun full validation.";
        } else if (!validation.startupOk) {
            gaps.add("The latest demo startup did not succeed. " + truncate(validation.startupMessage, 600));
            action = "Fix the startup failure and confirm the vulnerable endpoint is reachable.";
        } else {
            gaps.addAll(validation.pocEvidenceGaps);
            if (gaps.isEmpty()) gaps.add("The latest PoC execution lacks complete observed exploitation evidence.");
            action = "Complete poc/exploit.sh with startup, request, response and final exploit-effect evidence; "
                    + "check the actual CVE success signal and exit nonzero on failure, then rerun validation.";
        }
        return new VerificationReview("unverified", "unverified", String.join(" ", gaps),
                Collections.emptyList(), gaps, Collections.emptyList(), Collections.singletonList(action));
    }

    static VerificationReview fallback(ValidationResult validation) {
        String reason = "Independent verification review was unavailable; exploitation remains unverified.";
        List<String> gaps = new ArrayList<>();
        gaps.add("An independent CVE-specific review of the latest execution evidence is required.");
        if (validation == null || !validation.executionReady()) {
            VerificationReview execution = executionFailure(validation);
            reason = execution.reason + " " + reason;
            gaps.addAll(execution.missingEvidence);
        }
        return new VerificationReview("unverified", "unverified", reason, Collections.emptyList(), gaps,
                Collections.singletonList("Structured independent review was unavailable."),
                Collections.singletonList("Complete execution validation if needed, then retry independent verification review."));
    }

    boolean requiresRevision() {
        return "unverified".equals(pocStatus);
    }

    Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("verdict", verdict);
        out.put("pocStatus", pocStatus);
        out.put("reason", reason);
        out.put("matchedSignals", matchedSignals);
        out.put("missingEvidence", missingEvidence);
        out.put("falsePositiveRisks", falsePositiveRisks);
        out.put("nextActions", nextActions);
        return out;
    }

    static String normalizeVerdict(String verdict) {
        String value = verdict == null ? "" : verdict.trim().toLowerCase(Locale.ROOT);
        if ("verified".equals(value) || "unverified".equals(value) || "skipped".equals(value)) return value;
        return "inconclusive";
    }

    static String normalizePocStatus(String pocStatus, String verdict) {
        String value = pocStatus == null ? "" : pocStatus.trim().toLowerCase(Locale.ROOT);
        if ("verified".equals(value) || "unverified".equals(value) || "skipped".equals(value)) return value;
        return "unverified";
    }
}
