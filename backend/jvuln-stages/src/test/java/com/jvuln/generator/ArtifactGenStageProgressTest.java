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
        assertTrue(Files.exists(ctx.getWorkspacePath().resolve("poc/exploit.sh")));
        assertTrue(responses.isEmpty());
        verify(validation, times(1)).validateArtifacts(any(), eq("full"));
        JsonNode output = mapper.readTree(ctx.getWorkspacePath().resolve("stages/4_artifacts.json").toFile());
        assertEquals(11, output.path("agentTurns").asInt());
        assertFalse(output.has("abortReason"));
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
        ValidationResult passed = new ValidationResult("full");
        passed.compileOk = true;
        passed.startupOk = true;
        passed.pocVerified = true;
        when(validation.validateArtifacts(any(), anyString())).thenReturn(passed);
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
        VerificationReview review = VerificationReview.fromJson(
                mapper.createObjectNode().put("verdict", "verified").put("pocStatus", "verified"));
        when(reviewer.reviewGeneratedArtifacts(any(), any(), nullable(JsonNode.class),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(review);
        when(reviewer.mergeSummaryWithReview(any(), any())).thenAnswer(call -> call.getArgument(0));
        when(reviewer.buildFinishAcceptedMessage(any())).thenReturn("Finish accepted");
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
}
