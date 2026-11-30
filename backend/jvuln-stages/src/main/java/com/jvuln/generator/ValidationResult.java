package com.jvuln.generator;

import com.fasterxml.jackson.databind.JsonNode;
import com.jvuln.util.PocExecutionEvidence;
import com.jvuln.util.PocStep;
import com.jvuln.util.ValueUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class ValidationResult {
    final String focus;
    boolean compileOk;
    boolean startupOk;
    boolean pocExecutionOk;
    // Set only after an independent reviewer accepts the latest execution evidence.
    boolean pocVerified;
    Integer pocExitCode;
    boolean pocOutputTruncated;
    String compileMessage = "";
    String startupMessage = "";
    String pocMessage = "";
    final List<PocStep> pocSteps = new ArrayList<>();
    final List<String> pocEvidenceGaps = new ArrayList<>();
    final Map<String, Object> artifacts = new LinkedHashMap<>();
    Map<String, Object> runtimeTrace;

    ValidationResult(String focus) {
        this.focus = focus == null ? "full" : focus;
    }

    void recordPocExecution(int exitCode, String output) {
        recordPocExecution(exitCode, output, false);
    }

    void recordPocExecution(int exitCode, String output, boolean outputTruncated) {
        pocExitCode = exitCode;
        pocOutputTruncated = outputTruncated;
        pocVerified = false;
        pocSteps.clear();
        pocSteps.addAll(PocStep.parse(output));
        pocEvidenceGaps.clear();
        pocEvidenceGaps.addAll(PocExecutionEvidence.missingEvidence(pocExitCode, pocSteps, pocOutputTruncated));
        pocExecutionOk = pocEvidenceGaps.isEmpty();
        pocMessage = ArtifactGenUtils.truncate(output, 4000);
        if (!pocExecutionOk) {
            pocMessage = "PoC execution evidence incomplete: " + String.join(" ", pocEvidenceGaps)
                    + (pocMessage.trim().isEmpty() ? "" : "\n\nObserved output:\n" + pocMessage);
        }
    }

    boolean executionReady() {
        return compileOk && startupOk && pocExecutionOk
                && PocExecutionEvidence.missingEvidence(pocExitCode, pocSteps, pocOutputTruncated).isEmpty();
    }

    // Add the latest PoC run to compile/startup checks, replacing stale PoC evidence.
    void mergePocFrom(ValidationResult other) {
        if (other == null) return;
        pocExecutionOk = other.pocExecutionOk;
        pocVerified = other.pocVerified;
        pocExitCode = other.pocExitCode;
        pocOutputTruncated = other.pocOutputTruncated;
        pocMessage = other.pocMessage;
        pocSteps.clear();
        pocSteps.addAll(other.pocSteps);
        pocEvidenceGaps.clear();
        pocEvidenceGaps.addAll(other.pocEvidenceGaps);
        artifacts.clear();
        artifacts.putAll(other.artifacts);
        runtimeTrace = other.runtimeTrace;
    }

    String summary() {
        return "compileOk=" + compileOk + ", startupOk=" + startupOk + ", pocExecutionOk=" + pocExecutionOk
                + ", pocVerified=" + pocVerified + ", pocExitCode=" + pocExitCode
                + (pocMessage.isEmpty() ? "" : ", pocMessage=" + pocMessage);
    }

    Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("focus", focus);
        out.put("compileOk", compileOk);
        out.put("startupOk", startupOk);
        out.put("pocExecutionOk", pocExecutionOk);
        out.put("pocVerified", pocVerified && executionReady());
        out.put("pocExitCode", pocExitCode);
        out.put("pocOutputTruncated", pocOutputTruncated);
        out.put("compileMessage", compileMessage);
        out.put("startupMessage", startupMessage);
        out.put("pocMessage", pocMessage);
        out.put("pocSteps", PocStep.toMaps(pocSteps));
        out.put("pocEvidenceGaps", pocEvidenceGaps);
        out.put("artifacts", artifacts);
        if (runtimeTrace != null) out.put("runtimeTrace", runtimeTrace);
        return out;
    }

    static ValidationResult fromJson(JsonNode node) {
        ValidationResult result = new ValidationResult(node.path("focus").asText("full"));
        result.compileOk = node.path("compileOk").asBoolean(false);
        result.startupOk = node.path("startupOk").asBoolean(false);
        result.compileMessage = node.path("compileMessage").asText("");
        result.startupMessage = node.path("startupMessage").asText("");
        result.pocMessage = node.path("pocMessage").asText("");
        result.pocSteps.addAll(PocStep.fromJson(node.path("pocSteps")));
        JsonNode exitCode = node.path("pocExitCode");
        result.pocExitCode = exitCode.isIntegralNumber() ? exitCode.intValue() : null;
        result.pocOutputTruncated = node.path("pocOutputTruncated").asBoolean(false);
        result.pocEvidenceGaps.addAll(PocExecutionEvidence.missingEvidence(result.pocExitCode, result.pocSteps,
                result.pocOutputTruncated));
        result.pocExecutionOk = node.path("pocExecutionOk").asBoolean(false) && result.pocEvidenceGaps.isEmpty();
        // Saved claims are historical diagnostics, never verification for a new attempt.
        result.pocVerified = false;
        result.artifacts.putAll(ValueUtils.jsonFields(node.path("artifacts")));
        JsonNode traceNode = node.path("runtimeTrace");
        if (traceNode.isObject()) {
            result.runtimeTrace = ValueUtils.jsonFields(traceNode);
        }
        return result;
    }

}
