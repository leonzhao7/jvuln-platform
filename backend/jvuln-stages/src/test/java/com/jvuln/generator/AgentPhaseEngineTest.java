package com.jvuln.generator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AgentPhaseEngineTest {
    @TempDir
    Path workspace;

    private final ObjectMapper mapper = new ObjectMapper();
    private final AgentPhaseEngine engine = new AgentPhaseEngine(new LlmHelper(mapper));
    private final AgentToolExecutor tools = new AgentToolExecutor();

    @Test
    void planThenVariableLengthPocInspectionDoesNotTripGuard() throws Exception {
        AgentContext ctx = newContext();
        acceptPlan(ctx);
        engine.updateProgressGuard(ctx);
        assertEquals(0, ctx.noProgressTurns);

        String[] files = {"PROJECT-MANIFEST.txt", "README.md", "poc.xml", "pom.xml", "Dockerfile",
                "compose.yml", "config.yml", "setup.sh", "payload.java", "prerequisites.md"};
        for (String file : files) {
            String path = "references/poc-project/" + file;
            putFile(path, "Relevant PoC/EXP evidence from " + file);
            tools.doReadFile(ctx, readInput(path));
            engine.updateProgressGuard(ctx);
            assertNull(ctx.abortReason, "Stopped while inspecting " + file);
            assertEquals(0, ctx.noProgressTurns);
        }
        assertTrue(ctx.writtenFiles.isEmpty());
        assertEquals(files.length, ctx.inspectedContent.size());

        tools.doWriteFiles(ctx, writeInput("poc/exploit.sh", "#!/bin/bash\nexit 1\n"));
        engine.updateProgressGuard(ctx);
        assertNull(ctx.abortReason);
        assertEquals(0, ctx.noProgressTurns);
    }

    @Test
    void repeatedReadsAcrossPathAliasesAndToolsStopAfterThreeStalledTurns() throws Exception {
        AgentContext ctx = newContext();
        acceptPlan(ctx);
        engine.updateProgressGuard(ctx);
        putFile("references/README.md", "PoC setup and payload");
        tools.doReadFile(ctx, readInput("references/README.md"));
        engine.updateProgressGuard(ctx);

        tools.doReadFile(ctx, readInput("references/./README.md"));
        engine.updateProgressGuard(ctx);
        assertEquals(1, ctx.noProgressTurns);
        tools.doReadLog(ctx, readInput("references/README.md"));
        engine.updateProgressGuard(ctx);
        assertEquals(2, ctx.noProgressTurns);
        assertNull(ctx.abortReason);
        tools.doReadFile(ctx, readInput("references/README.md"));
        engine.updateProgressGuard(ctx);
        assertEquals(3, ctx.noProgressTurns);
        assertEquals(1, ctx.inspectedContent.size());
        assertTrue(ctx.abortReason.contains("minimal_candidate_missing"));
    }

    @Test
    void failedReadsDoNotCountAsEvidence() {
        AgentContext ctx = newContext();
        for (int turn = 1; turn <= GeneratorConstants.MAX_NO_PROGRESS_TURNS; turn++) {
            assertThrows(Exception.class, () -> tools.doReadFile(ctx, readInput("references/missing.md")));
            engine.updateProgressGuard(ctx);
            assertEquals(turn, ctx.noProgressTurns);
        }
        assertEquals(0, ctx.inspectedContent.size());
        assertNotNull(ctx.abortReason);
    }

    @Test
    void emptyFilesDoNotCountAsEvidence() throws Exception {
        AgentContext ctx = newContext();
        putFile("references/empty.txt", " \n\t");
        tools.doReadFile(ctx, readInput("references/empty.txt"));
        engine.updateProgressGuard(ctx);
        assertEquals(0, ctx.inspectedContent.size());
        assertEquals(1, ctx.noProgressTurns);
    }

    @Test
    void changedLogContentResetsStallCounter() throws Exception {
        AgentContext ctx = newContext();
        putFile("poc/poc-output.log", "First observation\n");
        tools.doReadLog(ctx, readInput("poc/poc-output.log"));
        engine.updateProgressGuard(ctx);
        tools.doReadLog(ctx, readInput("poc/poc-output.log"));
        engine.updateProgressGuard(ctx);
        assertEquals(1, ctx.noProgressTurns);

        putFile("poc/poc-output.log", "First observation\nNew runtime evidence\n");
        tools.doReadLog(ctx, readInput("poc/poc-output.log"));
        engine.updateProgressGuard(ctx);
        assertEquals(0, ctx.noProgressTurns);
        assertEquals(2, ctx.inspectedContent.size());
    }

    @Test
    void returningToPreviouslySeenContentDoesNotCountAgain() throws Exception {
        AgentContext ctx = newContext();
        for (String content : new String[]{"Version A", "Version B", "Version A"}) {
            putFile("references/README.md", content);
            tools.doReadFile(ctx, readInput("references/README.md"));
            engine.updateProgressGuard(ctx);
        }
        assertEquals(2, ctx.inspectedContent.size());
        assertEquals(1, ctx.noProgressTurns);
    }

    @Test
    void identicalWritesDoNotBypassGuard() throws Exception {
        AgentContext ctx = newContext();
        ObjectNode input = writeInput("poc/exploit.sh", "#!/bin/bash\nexit 1\n");
        tools.doWriteFiles(ctx, input);
        engine.updateProgressGuard(ctx);
        assertEquals(0, ctx.noProgressTurns);

        for (int turn = 0; turn < GeneratorConstants.MAX_NO_PROGRESS_TURNS; turn++) {
            tools.doWriteFiles(ctx, input);
            engine.updateProgressGuard(ctx);
        }
        assertEquals(1, ctx.artifactRevisions);
        assertNotNull(ctx.abortReason);
    }

    @Test
    void newValidationStateCountsButRepeatedValidationDoesNot() {
        AgentContext ctx = newContext();
        ctx.lastValidation = new ValidationResult("compile");
        engine.updateProgressGuard(ctx);
        assertEquals(0, ctx.noProgressTurns);
        ctx.lastValidation = new ValidationResult("compile");
        engine.updateProgressGuard(ctx);
        assertEquals(1, ctx.noProgressTurns);
        ctx.lastValidation.compileOk = true;
        engine.updateProgressGuard(ctx);
        assertEquals(0, ctx.noProgressTurns);
    }

    @Test
    void responsesWithoutToolProgressTripGuard() {
        AgentContext ctx = newContext();
        for (int turn = 0; turn < GeneratorConstants.MAX_NO_PROGRESS_TURNS; turn++) {
            engine.updateProgressGuard(ctx);
        }
        assertNotNull(ctx.abortReason);
    }

    @Test
    void executionReadinessDoesNotLockRepairsBeforeIndependentReview() {
        AgentContext ctx = newContext();
        acceptPlan(ctx);
        ValidationResult result = new ValidationResult("full");
        result.compileOk = true;
        result.startupOk = true;
        result.recordPocExecution(0, "##JV-STEP side=server phase=startup label=Ready\nHTTP 200\n"
                + "##JV-STEP side=client phase=request label=Payload\nPOST /probe run-42\n"
                + "##JV-STEP side=server phase=response label=Response\nHTTP 200 run-42\n"
                + "##JV-STEP side=server phase=verify label=Effect\nMarker contains run-42\n");
        ctx.recordValidation(result);
        ctx.phase = AgentPhase.FINISHED;
        ctx.phase = engine.nextPhaseAfterValidation(ctx, result, 10);
        assertEquals(AgentPhase.POC_FIX, ctx.phase);
        assertTrue(engine.isToolAllowed(ctx.phase, "write_files"));
        assertEquals("poc_review_pending", engine.buildPhaseDirective(ctx, result).gap);
        assertTrue(engine.buildAutoValidationFeedback(ctx, result, "full").contains("not verified"));

        ctx.recordReview(VerificationReview.fromJson(mapper.createObjectNode().put("verdict", "unverified")
                .put("pocStatus", "unverified").put("reason", "Missing CVE-specific effect")));
        assertEquals("poc_review_rejected", engine.buildPhaseDirective(ctx, result).gap);
        assertTrue(engine.isToolAllowed(ctx.phase, "write_files"));
    }

    private AgentContext newContext() {
        AgentContext ctx = new AgentContext(workspace, null);
        engine.initializeProgressGuard(ctx);
        return ctx;
    }

    private void acceptPlan(AgentContext ctx) {
        ObjectNode input = mapper.createObjectNode();
        input.put("goal", "Build CVE-2021-21350 reproduction environment");
        input.putArray("firstBatchFiles").add("vuln-demo/pom.xml").add("poc/exploit.sh");
        input.putArray("validationSequence").add("compile").add("startup").add("poc");
        ctx.executionPlan = ExecutionPlan.fromJson(input);
        ctx.phase = AgentPhase.GENERATE_MINIMAL;
        engine.buildPhaseDirective(ctx, null);
    }

    private ObjectNode readInput(String path) {
        return mapper.createObjectNode().put("path", path);
    }

    private ObjectNode writeInput(String path, String content) {
        ObjectNode input = mapper.createObjectNode();
        input.putArray("files").addObject().put("path", path).put("content", content);
        return input;
    }

    private void putFile(String path, String content) throws Exception {
        Path target = workspace.resolve(path);
        Files.createDirectories(target.getParent());
        Files.write(target, content.getBytes(StandardCharsets.UTF_8));
    }
}
