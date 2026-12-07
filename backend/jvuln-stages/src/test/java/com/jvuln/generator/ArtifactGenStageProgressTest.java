package com.jvuln.generator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.generator.workspace.WorkspaceFileRenderer;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.pipeline.model.StageResult;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.entity.JavaProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ArtifactGenStageProgressTest {
    private static final String CVE = "CVE-2021-21350";

    @TempDir
    Path workspaceRoot;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Queue<LlmResponse> responses = new ArrayDeque<>();
    private final LlmClient llm = mock(LlmClient.class);
    private final ValidationEngine validation = mock(ValidationEngine.class);
    private final Queue<VerificationReview> reviewResults = new ArrayDeque<>();

    @Test
    void stageReadsReferencesForMoreThanThreeTurnsBeforeWriting() throws Exception {
        PipelineContext ctx = pipelineContext();
        ObjectNode plan = mapper.createObjectNode().put("goal", "Build " + CVE + " reproduction environment");
        plan.putArray("firstBatchFiles").add("poc/exploit.sh");
        plan.putArray("validationSequence").add("compile").add("startup").add("poc");
        responses.add(toolResponse("submit_plan", plan));
        for (int file = 0; file < 8; file++) {
            String path = "references/poc-project/material-" + file + ".md";
            Path target = ctx.getWorkspacePath().resolve(path);
            Files.createDirectories(target.getParent());
            Files.write(target, ("PoC reference material " + file).getBytes(StandardCharsets.UTF_8));
            responses.add(toolResponse("read_file", mapper.createObjectNode().put("path", path)));
        }
        ObjectNode files = mapper.createObjectNode();
        files.putArray("files").addObject().put("path", "poc/exploit.sh")
                .put("content", "#!/bin/bash\nexit 1\n");
        responses.add(toolResponse("write_files", files));
        responses.add(toolResponse("finish", mapper.createObjectNode().put("poc_status", "verified")));

        StageResult result = stage().execute(ctx);

        assertTrue(result.isSuccess(), result.getErrorMessage());
        assertFalse(Files.exists(ctx.getWorkspacePath().resolve("patches/source")), "Verified Stage 4 must release both source snapshots");
        assertTrue(Files.exists(ctx.getWorkspacePath().resolve("poc/exploit.sh")));
        assertTrue(responses.isEmpty());
        verify(validation, times(2)).validateArtifacts(any(), eq("full"));
        JsonNode output = mapper.readTree(ctx.getWorkspacePath().resolve("stages/4_artifacts.json").toFile());
        assertEquals(11, output.path("agentTurns").asInt());
        assertFalse(output.has("abortReason"));
    }

    @Test
    void reviewerRejectionAllowsAnotherWriteAndFreshValidation() throws Exception {
        PipelineContext ctx = pipelineContext();
        responses.add(toolResponse("submit_plan", planInput()));
        responses.add(toolResponse("write_files", writeInput("#!/bin/bash\n# first candidate\n")));
        responses.add(new LlmResponse("", 0, 0, "test", "tool_calls", java.util.Arrays.asList(
                LlmRequest.ContentBlock.toolUse("finish-for-review", "finish", mapper.createObjectNode().put("poc_status", "verified")),
                LlmRequest.ContentBlock.toolUse("after-finish-tool", "read_log", mapper.createObjectNode().put("path", "poc/missing.log")))));
        responses.add(toolResponse("write_files", writeInput("#!/bin/bash\n# corrected candidate\n")));
        responses.add(toolResponse("finish", mapper.createObjectNode().put("poc_status", "verified")));
        reviewResults.add(VerificationReview.fromJson(mapper.createObjectNode().put("verdict", "unverified")
                .put("pocStatus", "unverified").put("reason", "The first candidate did not exercise the real CVE path.")));
        reviewResults.add(acceptedReview());

        StageResult result = stage().execute(ctx);

        assertTrue(result.isSuccess(), result.getErrorMessage());
        assertTrue(responses.isEmpty());
        assertTrue(reviewResults.isEmpty());
        assertTrue(new String(Files.readAllBytes(ctx.getWorkspacePath().resolve("poc/exploit.sh")),
                StandardCharsets.UTF_8).contains("corrected candidate"));
        verify(validation, times(4)).validateArtifacts(any(), eq("full"));
        JsonNode output = mapper.readTree(ctx.getWorkspacePath().resolve("stages/4_artifacts.json").toFile());
        assertEquals(1, output.path("reviewRevisions").asInt());
        assertEquals(5, output.path("agentTurns").asInt());
        assertTrue(output.path("validation").path("pocVerified").asBoolean());
        String transcript = new String(Files.readAllBytes(ctx.getWorkspacePath().resolve("stages/4_transcript.jsonl")),
                StandardCharsets.UTF_8);
        assertTrue(transcript.contains("finish() already reviewed this batch"));
        ArgumentCaptor<LlmRequest> requests = ArgumentCaptor.forClass(LlmRequest.class);
        verify(llm, atLeastOnce()).chat(requests.capture());
        assertTrue(requests.getAllValues().stream().flatMap(request -> request.getMessages().stream())
                .map(LlmRequest.Message::getContentBlocks).filter(java.util.Objects::nonNull)
                .flatMap(java.util.Collection::stream).anyMatch(block -> "after-finish-tool".equals(block.getToolUseId())
                        && block.isError() && block.getToolResultContent() != null));
    }

    @Test
    void finishInAWriteBatchCannotBypassTheActualFinalExecution() throws Exception {
        PipelineContext ctx = pipelineContext();
        ValidationResult stub = new ValidationResult("full");
        stub.compileOk = true;
        stub.startupOk = true;
        stub.recordPocExecution(0, "");
        when(validation.validateArtifacts(any(), anyString())).thenReturn(readyValidation(), stub);
        responses.add(toolResponse("submit_plan", planInput()));
        responses.add(toolResponse("write_files", writeInput("#!/bin/bash\n# first candidate\n")));
        responses.add(new LlmResponse("", 0, 0, "test", "tool_calls", java.util.Arrays.asList(
                LlmRequest.ContentBlock.toolUse("write-stub", "write_files", writeInput("#!/bin/bash\n## noop\n")),
                LlmRequest.ContentBlock.toolUse("claim-success", "finish", mapper.createObjectNode().put("poc_status", "verified")))));
        for (int retry = 0; retry < GeneratorConstants.MAX_REVIEW_REVISIONS; retry++) {
            responses.add(toolResponse("finish", mapper.createObjectNode().put("poc_status", "verified")));
        }

        StageResult result = stage().execute(ctx);

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("no structured execution evidence"));
        assertTrue(Files.isRegularFile(ctx.getWorkspacePath().resolve("patches/source/before/C.java")), "Failed reproduction must retain sources");
        assertTrue(responses.isEmpty());
        verify(validation, times(6)).validateArtifacts(any(), eq("full"));
        JsonNode output = mapper.readTree(ctx.getWorkspacePath().resolve("stages/4_artifacts.json").toFile());
        assertEquals("unverified", output.path("pocStatus").asText());
        assertFalse(output.path("validation").path("pocVerified").asBoolean());
        assertTrue(output.path("validation").path("pocSteps").isEmpty());
        assertEquals(4, output.path("reviewRevisions").asInt());
    }

    @Test
    void failedFinalExecutionCannotReuseAnEarlierSuccessfulAutoValidation() throws Exception {
        PipelineContext ctx = pipelineContext();
        ValidationResult failed = new ValidationResult("full");
        failed.compileOk = true;
        failed.startupOk = true;
        failed.recordPocExecution(0, "");
        when(validation.validateArtifacts(any(), anyString())).thenReturn(readyValidation(), failed);
        responses.add(toolResponse("submit_plan", planInput()));
        responses.add(toolResponse("write_files", writeInput("#!/bin/bash\n## noop\n")));
        for (int attempt = 0; attempt <= GeneratorConstants.MAX_REVIEW_REVISIONS; attempt++) {
            responses.add(toolResponse("finish", mapper.createObjectNode().put("poc_status", "verified")));
        }

        StageResult result = stage().execute(ctx);

        assertFalse(result.isSuccess());
        assertTrue(responses.isEmpty());
        verify(validation, times(6)).validateArtifacts(any(), eq("full"));
        JsonNode output = mapper.readTree(ctx.getWorkspacePath().resolve("stages/4_artifacts.json").toFile());
        assertEquals("unverified", output.path("pocStatus").asText());
        assertFalse(output.path("validation").path("pocExecutionOk").asBoolean());
        assertFalse(output.path("validation").path("pocVerified").asBoolean());
        assertTrue(output.path("validation").path("pocSteps").isEmpty());
    }

    @Test
    void threeEmptyTurnsStopWithoutValidatingAnUnwrittenCandidateDuringTheLoop() throws Exception {
        PipelineContext ctx = pipelineContext();
        for (int turn = 0; turn < 3; turn++) {
            responses.add(new LlmResponse("Still considering the task", 0, 0, "test", "stop"));
        }

        StageResult result = stage().execute(ctx);

        assertFalse(result.isSuccess());
        assertTrue(result.getErrorMessage().contains("3 consecutive no-progress turns"));
        assertTrue(responses.isEmpty());
        // The terminal validation still records the final workspace state once.
        verify(validation, times(1)).validateArtifacts(any(), eq("full"));
        verify(llm, times(4)).chat(any());
        JsonNode output = mapper.readTree(ctx.getWorkspacePath().resolve("stages/4_artifacts.json").toFile());
        assertEquals(3, output.path("agentTurns").asInt());
    }

    private PipelineContext pipelineContext() throws Exception {
        WorkspaceManager workspace = new WorkspaceManager(workspaceRoot.toString(), mapper);
        workspace.initCveWorkspace(CVE);
        Path cve = workspace.getCvePath(CVE);
        Files.write(cve.resolve("patches/source/before/C.java"), "class C {}".getBytes(StandardCharsets.UTF_8));
        Files.write(cve.resolve("patches/source/after/C.java"), "class C {}".getBytes(StandardCharsets.UTF_8));
        Files.write(com.jvuln.util.SourceSnapshots.manifest(cve),
                "{\"state\":\"retained\",\"before\":{\"path\":\"patches/source/before\",\"javaFileCount\":1},\"after\":{\"path\":\"patches/source/after\",\"javaFileCount\":1}}".getBytes(StandardCharsets.UTF_8));
        PipelineContext ctx = new PipelineContext(CVE, workspace.getCvePath(CVE), llm, workspace);
        for (int number = 1; number <= 3; number++) {
            ctx.getCompletedStages().put(number,
                    StageResult.success(number, "Stage " + number, Collections.emptyMap()));
        }
        // The first LLM request builds the verification plan, before the agent loop.
        responses.add(new LlmResponse("{}", 0, 0, "test", "stop"));
        when(llm.chat(any())).thenAnswer(call -> {
            assertFalse(responses.isEmpty(), "Unexpected extra LLM turn");
            return responses.remove();
        });
        when(validation.validateArtifacts(any(), anyString())).thenAnswer(call -> readyValidation());
        return ctx;
    }

    private ArtifactGenStage stage() throws Exception {
        LlmHelper helper = new LlmHelper(mapper);
        AgentPhaseEngine phases = new AgentPhaseEngine(helper);
        AttemptMemoryManager memory = new AttemptMemoryManager(mapper, helper);
        WorkspaceFileRenderer renderer = new WorkspaceFileRenderer();
        JavaProfileResolver profiles = mock(JavaProfileResolver.class);
        JavaProfile profile = new JavaProfile();
        profile.setName("java-08");
        profile.setJavaVersion("8");
        profile.setSpringBootVersion("2.7.18");
        profile.setJavaHome(System.getProperty("java.home"));
        when(profiles.resolveJavaProfile(any(), any(), anyString())).thenReturn(profile);
        ReviewEngine reviewer = mock(ReviewEngine.class);
        when(reviewer.reviewGeneratedArtifacts(any(), any(), nullable(JsonNode.class),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> {
                    assertTrue(Files.isRegularFile(workspaceRoot.resolve(CVE + "/patches/source/before/C.java")));
                    assertTrue(Files.isRegularFile(workspaceRoot.resolve(CVE + "/patches/source/after/C.java")));
                    return reviewResults.isEmpty() ? acceptedReview() : reviewResults.remove();
                });
        when(reviewer.mergeSummaryWithReview(any(), any())).thenAnswer(call -> call.getArgument(0));
        when(reviewer.buildFinishAcceptedMessage(any())).thenReturn("Finish accepted");
        when(reviewer.buildReviewerFeedback(any(), anyInt())).thenReturn("Fix the missing CVE evidence and retry.");
        return new ArtifactGenStage(new PromptRegistry(), mapper, null, renderer,
                new AgentToolExecutor(), phases, helper, validation, reviewer, memory,
                new SkeletonWriter(), new ContextBuilder(helper, renderer, memory, mapper),
                new ToolDefinitionBuilder(phases),
                new StageDataExtractor(mapper, mock(MavenSourcePackageScanner.class)), profiles);
    }

    private LlmResponse toolResponse(String name, JsonNode input) {
        return new LlmResponse("", 0, 0, "test", "tool_calls",
                Collections.singletonList(LlmRequest.ContentBlock.toolUse("call-" + responses.size(), name, input)));
    }

    private ObjectNode planInput() {
        ObjectNode plan = mapper.createObjectNode().put("goal", "Build " + CVE + " reproduction environment");
        plan.putArray("firstBatchFiles").add("poc/exploit.sh");
        plan.putArray("validationSequence").add("compile").add("startup").add("poc");
        return plan;
    }

    private ObjectNode writeInput(String content) {
        ObjectNode files = mapper.createObjectNode();
        files.putArray("files").addObject().put("path", "poc/exploit.sh").put("content", content);
        return files;
    }

    private VerificationReview acceptedReview() {
        ObjectNode node = mapper.createObjectNode().put("verdict", "verified").put("pocStatus", "verified")
                .put("reason", "Observed the unique run-42 CVE effect after the payload request.");
        node.putArray("matchedSignals").add("Unique run-42 marker from the vulnerable library path");
        return VerificationReview.fromJson(node);
    }

    private ValidationResult readyValidation() {
        ValidationResult passed = new ValidationResult("full");
        passed.compileOk = true;
        passed.startupOk = true;
        passed.recordPocExecution(0, "##JV-STEP side=server phase=startup label=Ready\nHTTP 200\n"
                + "##JV-STEP side=client phase=request label=Payload\nPOST /probe run-42\n"
                + "##JV-STEP side=server phase=response label=Response\nHTTP 200 run-42\n"
                + "##JV-STEP side=server phase=verify label=Effect\nMarker contains run-42\n");
        return passed;
    }
}
