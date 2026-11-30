package com.jvuln.generator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.store.WorkspaceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PocVerificationTest {
    @TempDir
    Path workspaceRoot;
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final LlmHelper helper = new LlmHelper(mapper);
    private final ReviewEngine reviewer = new ReviewEngine(new PromptRegistry(), mapper, helper);

    @Test
    void genuineReviewerRejectionIsNeverOverriddenByAZeroExit() throws Exception {
        AgentContext ctx = context(readyValidation());
        when(llm.chat(any())).thenReturn(response("{\"verdict\":\"unverified\",\"pocStatus\":\"unverified\","
                + "\"reason\":\"The script only prints effects and never sends the exploit.\","
                + "\"missingEvidence\":[\"Actual exploit request and effect\"]}"));
        ctx.recordReview(review(ctx));
        assertEquals("unverified", ctx.verificationReview.pocStatus);
        assertFalse(ctx.lastValidation.pocVerified);
        assertTrue(ctx.verificationReview.requiresRevision());
        assertFalse(ctx.verificationReview.nextActions.isEmpty());
        assertEquals("unverified", ctx.buildOutput().get("pocStatus"));
    }

    @Test
    void positiveReviewerCannotBypassMissingExecutionEvidence() throws Exception {
        ValidationResult oldClaim = new ValidationResult("full");
        oldClaim.compileOk = true;
        oldClaim.startupOk = true;
        oldClaim.pocVerified = true;
        AgentContext ctx = context(oldClaim);
        ctx.recordReview(acceptedReview());
        assertEquals("unverified", ctx.verificationReview.pocStatus);
        assertFalse(ctx.lastValidation.pocVerified);
        assertEquals("unverified", review(ctx).pocStatus);
        verifyNoInteractions(llm);
    }

    @Test
    void reviewerAcceptanceRequiresBothExecutionAndCveSpecificMatchedEvidence() throws Exception {
        AgentContext ctx = context(readyValidation());
        Path script = ctx.cvePath.resolve("poc/exploit.sh");
        Files.createDirectories(script.getParent());
        Files.write(script, "#!/bin/bash\n# concise real PoC source\n".getBytes(StandardCharsets.UTF_8));
        when(llm.chat(any())).thenReturn(response(mapper.writeValueAsString(acceptedReview().toMap())));
        VerificationReview accepted = review(ctx);
        assertFalse(ctx.lastValidation.pocVerified, "Execution/readiness alone must not finalize verification");
        ctx.recordReview(accepted);
        assertTrue(ctx.lastValidation.pocVerified);
        assertEquals("verified", ctx.buildOutput().get("pocStatus"));
        ArgumentCaptor<LlmRequest> request = ArgumentCaptor.forClass(LlmRequest.class);
        verify(llm).chat(request.capture());
        String evidence = request.getValue().getMessages().get(0).getTextContent();
        assertTrue(evidence.contains("\"validation\""));
        assertTrue(evidence.contains("\"pocExecutionOk\" : true"));
        assertTrue(evidence.contains("run-42"));
        assertTrue(evidence.contains("concise real PoC source"));
    }

    @Test
    void malformedOrUnavailableIndependentReviewNeverTrustsAgentSuccessClaims() throws Exception {
        AgentContext ctx = context(readyValidation());
        ctx.summary = mapper.createObjectNode().put("poc_status", "verified");
        when(llm.chat(any())).thenReturn(response("this is not a structured review"));
        ctx.recordReview(review(ctx));
        assertEquals("unverified", ctx.verificationReview.pocStatus);
        assertTrue(ctx.verificationReview.reason.contains("unavailable"));
        assertFalse(ctx.lastValidation.pocVerified);
        assertEquals("unverified", ctx.buildOutput().get("pocStatus"));

        ctx.verificationReview = null;
        assertEquals("unverified", ctx.buildOutput().get("pocStatus"));
        assertEquals("unverified", VerificationReview.fallback(readyValidation()).pocStatus);
    }

    @Test
    void contradictoryOrUnsupportedVerifiedReviewsFailClosedAndKeepRepairActions() {
        for (String defect : new String[]{"status", "absentStatus", "signals", "missing", "risk", "reason"}) {
            ObjectNode node = mapper.valueToTree(acceptedReview().toMap());
            if ("status".equals(defect)) node.put("verdict", "unverified");
            if ("absentStatus".equals(defect)) node.remove("pocStatus");
            if ("signals".equals(defect)) node.putArray("matchedSignals");
            if ("missing".equals(defect)) node.putArray("missingEvidence").add("No actual effect");
            if ("risk".equals(defect)) node.putArray("falsePositiveRisks").add("Preexisting marker");
            if ("reason".equals(defect)) node.put("reason", "");
            VerificationReview review = VerificationReview.fromJson(node);
            assertEquals("unverified", review.pocStatus, defect);
            assertTrue(review.requiresRevision(), defect);
            assertFalse(review.nextActions.isEmpty(), defect);
        }
    }

    @Test
    void latestFailedExecutionReplacesEarlierSuccessAndAllItsPocEvidence() {
        ValidationResult earlier = readyValidation();
        earlier.pocVerified = true;
        earlier.runtimeTrace = java.util.Collections.singletonMap("summary", "earlier trace");
        ValidationResult failed = new ValidationResult("poc");
        failed.recordPocExecution(0, "");
        earlier.mergePocFrom(failed);
        assertTrue(earlier.compileOk);
        assertTrue(earlier.startupOk);
        assertFalse(earlier.pocExecutionOk);
        assertFalse(earlier.pocVerified);
        assertTrue(earlier.pocSteps.isEmpty());
        assertFalse(earlier.pocEvidenceGaps.isEmpty());
        assertNull(earlier.runtimeTrace);
    }

    @Test
    void legacyAndCurrentSavedSuccessCannotVerifyAFreshAttempt() throws Exception {
        JsonNode legacy = mapper.readTree("{\"focus\":\"full\",\"compileOk\":true,\"startupOk\":true,"
                + "\"pocVerified\":true,\"pocMessage\":\"\",\"pocSteps\":[]}");
        ValidationResult restored = ValidationResult.fromJson(legacy);
        assertFalse(restored.pocVerified);
        assertFalse(restored.pocExecutionOk);
        assertFalse(restored.pocEvidenceGaps.isEmpty());
        ValidationResult current = readyValidation();
        current.pocVerified = true;
        restored = ValidationResult.fromJson(mapper.valueToTree(current.toMap()));
        assertTrue(restored.pocExecutionOk);
        assertFalse(restored.pocVerified);

        AttemptMemory memory = new AttemptMemory();
        memory.lastValidation = current;
        memory.lastReview = acceptedReview();
        AgentContext ctx = context(new ValidationResult("full"));
        new AttemptMemoryManager(mapper, helper).restoreAgentContextFromMemory(ctx, memory);
        assertNull(ctx.verificationReview);
        assertFalse(ctx.lastValidation.pocExecutionOk);
        assertFalse(ctx.lastValidation.pocVerified);
        assertEquals("unverified", ctx.buildOutput().get("pocStatus"));
    }

    @Test
    void changingArtifactsInvalidatesAcceptedReviewBeforeTheNextValidation() throws Exception {
        AgentContext ctx = context(readyValidation());
        ctx.recordReview(acceptedReview());
        assertEquals("verified", ctx.buildOutput().get("pocStatus"));
        new AgentToolExecutor().writeWorkspaceFile(ctx, "poc/exploit.sh", "#!/bin/bash\n# incomplete\n");
        assertNull(ctx.verificationReview);
        assertFalse(ctx.lastValidation.pocVerified);
        assertFalse(ctx.lastValidation.pocExecutionOk);
        Map<String, Object> output = ctx.buildOutput();
        assertEquals("unverified", output.get("pocStatus"));
        assertFalse(mapper.valueToTree(output).path("validation").path("pocVerified").asBoolean());
    }

    private AgentContext context(ValidationResult validation) throws Exception {
        WorkspaceManager workspace = new WorkspaceManager(workspaceRoot.toString(), mapper);
        workspace.initCveWorkspace("CVE-2021-21350");
        Path path = workspace.getCvePath("CVE-2021-21350");
        PipelineContext pipe = new PipelineContext("CVE-2021-21350", path, llm, workspace);
        AgentContext ctx = new AgentContext(path, pipe);
        ctx.verificationPlan = VerificationPlan.fallback("XStream", "deserialization", "missing type denial");
        ctx.recordValidation(validation);
        return ctx;
    }

    private VerificationReview review(AgentContext ctx) {
        return reviewer.reviewGeneratedArtifacts(ctx.pipeCtx, ctx, ctx.summary,
                "{}", "{}", "{}", "{}", "{}", "{}", "{}", "XStream");
    }

    private LlmResponse response(String content) {
        return new LlmResponse(content, 0, 0, "test", "stop");
    }

    private VerificationReview acceptedReview() {
        ObjectNode node = mapper.createObjectNode().put("verdict", "verified").put("pocStatus", "verified")
                .put("reason", "The vulnerable library path produced the unique run-42 effect after the request.");
        node.putArray("matchedSignals").add("Observed unique run-42 effect from the CVE path after the payload request");
        return VerificationReview.fromJson(node);
    }

    private ValidationResult readyValidation() {
        ValidationResult result = new ValidationResult("full");
        result.compileOk = true;
        result.startupOk = true;
        result.recordPocExecution(0, "##JV-STEP side=server phase=startup label=Ready\nHTTP 200\n"
                + "##JV-STEP side=client phase=request label=Payload\nPOST /probe run-42\n"
                + "##JV-STEP side=server phase=response label=Response\nHTTP 200 run-42\n"
                + "##JV-STEP side=server phase=verify label=Effect\nMarker contains run-42\n");
        return result;
    }
}
