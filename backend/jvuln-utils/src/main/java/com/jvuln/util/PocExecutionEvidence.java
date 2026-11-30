package com.jvuln.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Checks execution evidence completeness; CVE-specific impact still requires independent review. */
public final class PocExecutionEvidence {
    private PocExecutionEvidence() {}

    public static List<String> missingEvidence(Integer exitCode, List<PocStep> steps) {
        return missingEvidence(exitCode, steps, false);
    }

    public static List<String> missingEvidence(Integer exitCode, List<PocStep> steps, boolean outputTruncated) {
        Set<String> gaps = new LinkedHashSet<>();
        if (outputTruncated) {
            gaps.add("PoC output was truncated; complete chronological execution evidence is required.");
        }
        if (exitCode == null) {
            gaps.add("No completed PoC execution is recorded.");
        } else if (exitCode != 0) {
            gaps.add("PoC execution failed with exit code " + exitCode + ".");
        }
        if (steps == null || steps.isEmpty()) {
            gaps.add("PoC produced no structured execution evidence (##JV-STEP). "
                    + "An empty or uninstrumented script cannot prove exploitation.");
            return new ArrayList<>(gaps);
        }

        boolean startup = false;
        boolean request = false;
        boolean response = false;
        boolean verify = false;
        boolean pendingRequest = false;
        for (PocStep step : steps) {
            if (step == null) {
                gaps.add("PoC timeline contains an invalid step.");
                continue;
            }
            if (!("client".equals(step.side) || "server".equals(step.side))) {
                gaps.add("PoC timeline step has an invalid client/server side.");
            }
            if (step.label.trim().isEmpty() || step.body.trim().isEmpty()) {
                gaps.add("PoC timeline markers must include labels and observed evidence bodies.");
            }
            switch (step.phase) {
                case "startup":
                    if (!"server".equals(step.side) || request) {
                        gaps.add("Server startup evidence must precede exploit requests.");
                    }
                    startup = true;
                    break;
                case "request":
                    if (!"client".equals(step.side) || !startup || pendingRequest) {
                        gaps.add("Each client request must follow startup or the preceding server response.");
                    }
                    request = true;
                    pendingRequest = true;
                    verify = false;
                    break;
                case "response":
                    if (!"server".equals(step.side) || !pendingRequest) {
                        gaps.add("Each server response must follow a client request.");
                    }
                    response = true;
                    pendingRequest = false;
                    break;
                case "verify":
                    if (!response || pendingRequest) {
                        gaps.add("Exploit effect verification must follow the observed request/response exchange.");
                    }
                    verify = true;
                    break;
                default:
                    gaps.add("PoC timeline step has an invalid phase: " + step.phase + ".");
            }
        }
        if (!startup) gaps.add("Missing server startup evidence.");
        if (!request) gaps.add("Missing exploit request evidence.");
        if (!response || pendingRequest) gaps.add("Missing server response evidence for an exploit request.");
        if (!verify) gaps.add("Missing final verification evidence of the CVE-specific exploit effect.");
        return new ArrayList<>(gaps);
    }
}
