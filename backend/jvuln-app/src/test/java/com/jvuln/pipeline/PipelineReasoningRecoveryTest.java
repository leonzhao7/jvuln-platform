package com.jvuln.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.generator.ManualVulnDemoValidator;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmProtocolCaller;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptManager;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.impl.OpenAiCompatClient;
import com.jvuln.pipeline.model.StageResult;
import com.jvuln.pipeline.stage.Stage;
import com.jvuln.reasoning.ReasoningStage;
import com.jvuln.store.CveTaskRepository;
import com.jvuln.store.StageRecordRepository;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.entity.CveTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PipelineReasoningRecoveryTest {
    private static final String CVE = "CVE-2021-25641";
    @TempDir Path directory;

    @Test
    void failedReasoningCanResumeWithCachedEvidenceAndClearTheFailure() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        WorkspaceManager workspace = new WorkspaceManager(directory.toString(), mapper);
        workspace.initCveWorkspace(CVE);
        Path sources = workspace.getCvePath(CVE).resolve("patches/source");
        Files.write(sources.resolve("before/C.java"), "class C {}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(sources.resolve("after/C.java"), "class C {}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(com.jvuln.util.SourceSnapshots.manifest(workspace.getCvePath(CVE)),
                "{\"state\":\"retained\",\"before\":{\"path\":\"patches/source/before\",\"javaFileCount\":1},\"after\":{\"path\":\"patches/source/after\",\"javaFileCount\":1}}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        workspace.writeStageData(CVE, 1, Collections.singletonMap("cveId", CVE));
        workspace.writeStageData(CVE, 2, Collections.singletonMap("analyzedFiles", Collections.emptyList()));
        workspace.writeRelevantDiff(CVE, "cached relevant patch evidence");
        byte[] stage1 = Files.readAllBytes(workspace.getStageFile(CVE, 1));
        byte[] stage2 = Files.readAllBytes(workspace.getStageFile(CVE, 2));

        LlmProtocolCaller caller = mock(LlmProtocolCaller.class);
        LlmCallerFactory factory = mock(LlmCallerFactory.class);
        when(factory.createCaller(any(), any())).thenReturn(caller);
        LlmConfigProvider.ActiveConfig config = new LlmConfigProvider.ActiveConfig(
                "http://unused", "", "test-model", "/v1/chat/completions");
        OpenAiCompatClient client = new OpenAiCompatClient(() -> config, factory, mapper,
                new PromptManager(new DefaultResourceLoader()), "unused", "", "unused", config.getEndpoint());
        LlmResponse tools = new LlmResponse("", 1, 1, "test-model", "tool_calls",
                Collections.singletonList(LlmRequest.ContentBlock.toolUse("call-read", "read",
                        mapper.createObjectNode().put("path", "/tmp/removed-source"))));
        LlmResponse json = new LlmResponse("{\"trigger_chain\":{\"summary\":\"from cached evidence\"},"
                + "\"code_analysis\":{},\"detection_points\":[]}", 2, 3, "test-model", "stop");
        when(caller.chat(any())).thenAnswer(invocation -> {
            assertEquals(CVE, LlmConversationContext.getCveId());
            assertEquals("cached relevant patch evidence", LlmConversationContext.getRelevantDiff());
            return tools;
        });

        CveTask task = new CveTask();
        task.setCveId(CVE);
        task.setStatus(CveTask.TaskStatus.FAILED);
        CveTaskRepository tasks = mock(CveTaskRepository.class);
        StageRecordRepository records = mock(StageRecordRepository.class);
        when(tasks.findByCveId(CVE)).thenReturn(Optional.of(task));
        when(records.findByCveIdAndStageNum(eq(CVE), anyInt())).thenReturn(Optional.empty());
        Stage intel = stage(1), patch = stage(2), artifacts = stage(4), report = stage(5);
        PipelineEngine engine = new PipelineEngine(Arrays.asList(intel, patch,
                new ReasoningStage(new PromptRegistry(), mapper), artifacts, report), workspace,
                client, tasks, records, Runnable::run, mock(ManualVulnDemoValidator.class));

        assertTrue(engine.execute(CVE, 3));
        assertEquals(CveTask.TaskStatus.FAILED, task.getStatus());
        assertFalse(workspace.isStageComplete(CVE, 3));
        assertFalse(engine.isRunning(CVE));
        verify(caller, times(2)).chat(any());
        verify(artifacts, never()).execute(any());

        doReturn(json).when(caller).chat(any());
        assertTrue(engine.execute(CVE, 3));
        assertEquals(CveTask.TaskStatus.COMPLETED, task.getStatus());
        assertTrue(workspace.isStageComplete(CVE, 3));
        verify(intel, never()).execute(any());
        verify(patch, never()).execute(any());
        verify(artifacts).execute(any());
        verify(report).execute(any());
        assertArrayEquals(stage1, Files.readAllBytes(workspace.getStageFile(CVE, 1)));
        assertArrayEquals(stage2, Files.readAllBytes(workspace.getStageFile(CVE, 2)));
        assertNull(LlmConversationContext.getCveId());
        assertNull(LlmConversationContext.getRelevantDiff());
    }

    private Stage stage(int number) throws Exception {
        Stage stage = mock(Stage.class);
        when(stage.number()).thenReturn(number);
        when(stage.name()).thenReturn("stage-" + number);
        when(stage.execute(any())).thenReturn(StageResult.success(number, "stage-" + number,
                Collections.emptyMap()));
        return stage;
    }
}
