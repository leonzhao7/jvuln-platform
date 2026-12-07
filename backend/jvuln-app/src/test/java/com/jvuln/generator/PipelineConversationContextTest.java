package com.jvuln.generator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.pipeline.PipelineEngine;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.pipeline.model.StageResult;
import com.jvuln.pipeline.stage.Stage;
import com.jvuln.store.CveTaskRepository;
import com.jvuln.store.StageRecordRepository;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.entity.CveTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PipelineConversationContextTest {
    private static final String A = "CVE-2026-1001";
    private static final String B = "CVE-2026-1002";
    @TempDir Path directory;
    private final CveTaskRepository tasks = mock(CveTaskRepository.class);
    private final StageRecordRepository records = mock(StageRecordRepository.class);
    private final LlmClient llm = mock(LlmClient.class);
    private final ManualVulnDemoValidator validator = mock(ManualVulnDemoValidator.class);
    private final Map<String, CveTask> taskData = new HashMap<>();
    private final List<String> llmCves = new ArrayList<>();
    private WorkspaceManager workspace;
    private PipelineEngine engine;
    private boolean failStage;

    @BeforeEach
    void setUp() {
        workspace = new WorkspaceManager(directory.toString(), new ObjectMapper());
        for (String cve : new String[]{A, B}) {
            CveTask task = new CveTask();
            task.setCveId(cve);
            taskData.put(cve, task);
        }
        when(tasks.findByCveId(anyString())).thenAnswer(invocation -> Optional.ofNullable(taskData.get(invocation.getArgument(0))));
        when(tasks.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(records.findByCveIdAndStageNum(anyString(), anyInt())).thenReturn(Optional.empty());
        when(records.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(llm.chat(any())).thenAnswer(invocation -> {
            llmCves.add(LlmConversationContext.getCveId());
            return new LlmResponse("answer", 1, 1, "test", "stop");
        });
        List<Stage> stages = new ArrayList<>();
        for (int i = 1; i <= 5; i++) stages.add(stage(i));
        engine = new PipelineEngine(stages, workspace, llm, tasks, records, Runnable::run, validator);
    }

    @AfterEach
    void clear() { LlmConversationContext.clear(); }

    @Test
    void normalAnalysisAndResumeBindTheCorrectCveForAllStageRequestsThenClearTheThread() {
        assertTrue(engine.execute(A, 1));
        assertEquals(Collections.nCopies(5, A), llmCves);
        assertEquals(CveTask.TaskStatus.COMPLETED, taskData.get(A).getStatus());
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());

        llmCves.clear();
        assertTrue(engine.execute(B, 1));
        assertEquals(Collections.nCopies(5, B), llmCves);
        llmCves.clear();
        assertTrue(engine.execute(A, 4));
        // The synthetic cached Stage 2 has no retained sources, so resume must rebuild Stages 2-4.
        assertEquals(Collections.nCopies(4, A), llmCves);
        assertEquals(CveTask.TaskStatus.COMPLETED, taskData.get(A).getStatus());
        assertFalse(engine.isRunning(A));
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
    }

    @Test
    void manualUploadValidationAndFollowingStagesShareTheCveScope() throws Exception {
        engine.execute(A, 1);
        llmCves.clear();
        when(validator.validateUploadedZip(any(), any(), any())).thenAnswer(invocation -> {
            PipelineContext context = invocation.getArgument(0);
            assertEquals(A, LlmConversationContext.getCveId());
            context.getLlmClient().chat(LlmRequest.generation(LlmPromptStage.ARTIFACT_GENERATION, "manual validation", "input"));
            return new ManualVulnDemoValidator.Result(true, Collections.singletonMap("source", "manual"), null);
        });
        assertTrue(engine.uploadVulnDemo(A, new byte[0]));
        assertEquals(Collections.nCopies(2, A), llmCves);
        assertEquals(CveTask.TaskStatus.COMPLETED, taskData.get(A).getStatus());
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
    }

    @Test
    void failuresInEitherExecutionPathCannotLeakCveContextIntoTheNextTask() throws Exception {
        failStage = true;
        assertTrue(engine.execute(A, 1));
        assertEquals(CveTask.TaskStatus.FAILED, taskData.get(A).getStatus());
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
        when(validator.validateUploadedZip(any(), any(), any())).thenAnswer(invocation -> {
            assertEquals(B, LlmConversationContext.getCveId());
            LlmConversationContext.setRelevantDiff("manual diff");
            throw new IOException("validation failed");
        });
        assertTrue(engine.uploadVulnDemo(B, new byte[0]));
        assertEquals(CveTask.TaskStatus.FAILED, taskData.get(B).getStatus());
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
        failStage = false;
        llmCves.clear();
        assertTrue(engine.execute(B, 1));
        assertEquals(Collections.nCopies(5, B), llmCves);
    }

    private Stage stage(int number) {
        return new Stage() {
            public int number() { return number; }
            public String name() { return "stage-" + number; }
            public StageResult execute(PipelineContext context) throws Exception {
                String cve = context.getCveId();
                assertEquals(cve, LlmConversationContext.getCveId());
                if (number == 1) assertNull(LlmConversationContext.getRelevantDiff());
                if (number == 2) {
                    LlmConversationContext.setRelevantDiff("diff-" + cve);
                    workspace.writeRelevantDiff(cve, "diff-" + cve);
                }
                if (number >= 3) assertEquals("diff-" + cve, LlmConversationContext.getRelevantDiff());
                if (number == 3 && failStage) throw new IOException("stage failed");
                context.getLlmClient().chat(LlmRequest.reasoning(LlmPromptStage.REASONING, "stage task", cve));
                Map<String, Object> data = Collections.singletonMap("stage", number);
                workspace.writeStageData(cve, number, data);
                return StageResult.success(number, name(), data);
            }
        };
    }
}
