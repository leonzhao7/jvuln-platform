package com.jvuln.generator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.store.WorkspaceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ManualVulnDemoValidatorTest {
    @TempDir
    Path workspaceRoot;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ValidationEngine validation = mock(ValidationEngine.class);
    private final ReviewEngine reviewer = mock(ReviewEngine.class);

    @Test void uploadedArchiveCannotOverwriteRetainedComponentSources() throws Exception {
        PipelineContext ctx = context(true);
        Path source = ctx.getWorkspacePath().resolve("patches/source/before/C.java");
        java.nio.file.Files.write(source, "original source".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("vuln-demo/../patches/source/before/C.java"));
            zip.write("replacement".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
        }
        assertThrows(java.io.IOException.class, () -> validator().validateUploadedZip(ctx, ctx.getWorkspacePath(), bytes.toByteArray()));
        assertEquals("original source", new String(java.nio.file.Files.readAllBytes(source), StandardCharsets.UTF_8));
        verifyNoInteractions(validation, reviewer);
    }

    @Test
    void uploadedNoopCannotBypassVerificationWithExitZero() throws Exception {
        PipelineContext ctx = context(true);
        ValidationResult stub = new ValidationResult("full");
        stub.compileOk = true;
        stub.startupOk = true;
        stub.recordPocExecution(0, "");
        when(validation.validateArtifacts(any(), eq("full"))).thenReturn(stub);

        ManualVulnDemoValidator.Result result = validator().validateUploadedZip(ctx, ctx.getWorkspacePath(), archive());

        assertFalse(result.success);
        assertTrue(result.failureReason.contains("no structured execution evidence"));
        JsonNode output = mapper.valueToTree(result.output);
        assertEquals("manual-upload", output.path("source").asText());
        assertEquals("unverified", output.path("pocStatus").asText());
        assertFalse(output.path("validation").path("pocVerified").asBoolean());
        verifyNoInteractions(reviewer);
    }

    @Test
    void uploadedExecutionIsVerifiedOnlyAfterIndependentReviewAcceptance() throws Exception {
        PipelineContext ctx = context(true);
        when(validation.validateArtifacts(any(), eq("full"))).thenReturn(readyValidation());
        ObjectNode accepted = mapper.createObjectNode().put("verdict", "verified").put("pocStatus", "verified")
                .put("reason", "The actual vulnerable path produced the unique run-42 effect.");
        accepted.putArray("matchedSignals").add("Unique run-42 effect observed after the exploit request");
        setReview(VerificationReview.fromJson(accepted));

        ManualVulnDemoValidator.Result result = validator().validateUploadedZip(ctx, ctx.getWorkspacePath(), archive());

        assertTrue(result.success, result.failureReason);
        JsonNode output = mapper.valueToTree(result.output);
        assertEquals("verified", output.path("pocStatus").asText());
        assertTrue(output.path("validation").path("pocVerified").asBoolean());
    }

    @Test
    void uploadedExecutionCannotOverrideReviewerRejection() throws Exception {
        PipelineContext ctx = context(true);
        when(validation.validateArtifacts(any(), eq("full"))).thenReturn(readyValidation());
        setReview(VerificationReview.fromJson(mapper.createObjectNode().put("verdict", "unverified")
                .put("pocStatus", "unverified").put("reason", "Synthetic effect rather than the CVE path.")));

        ManualVulnDemoValidator.Result result = validator().validateUploadedZip(ctx, ctx.getWorkspacePath(), archive());

        assertFalse(result.success);
        assertTrue(result.failureReason.contains("Synthetic effect"));
        assertFalse(mapper.valueToTree(result.output).path("validation").path("pocVerified").asBoolean());
    }

    @Test
    void missingCveEvidenceCannotBeReplacedByExecutionSuccess() throws Exception {
        PipelineContext ctx = context(false);
        when(validation.validateArtifacts(any(), eq("full"))).thenReturn(readyValidation());

        ManualVulnDemoValidator.Result result = validator().validateUploadedZip(ctx, ctx.getWorkspacePath(), archive());

        assertFalse(result.success);
        assertTrue(result.failureReason.contains("unavailable"));
        verifyNoInteractions(reviewer);
    }

    private PipelineContext context(boolean withEvidence) throws Exception {
        WorkspaceManager workspace = new WorkspaceManager(workspaceRoot.toString(), mapper);
        workspace.initCveWorkspace("CVE-2021-21350");
        if (withEvidence) {
            for (int stage = 1; stage <= 3; stage++) {
                workspace.writeStageData("CVE-2021-21350", stage, Collections.singletonMap("cveId", "CVE-2021-21350"));
            }
        }
        return new PipelineContext("CVE-2021-21350", workspace.getCvePath("CVE-2021-21350"), null, workspace);
    }

    private ManualVulnDemoValidator validator() {
        return new ManualVulnDemoValidator(validation, new AgentToolExecutor(), reviewer,
                new StageDataExtractor(mapper, mock(MavenSourcePackageScanner.class)));
    }

    private void setReview(VerificationReview review) {
        when(reviewer.reviewGeneratedArtifacts(any(), any(), nullable(JsonNode.class), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(review);
    }

    private byte[] archive() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("vuln-demo/pom.xml"));
            zip.write("<project/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("poc/exploit.sh"));
            zip.write("#!/bin/bash\n## noop\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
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
