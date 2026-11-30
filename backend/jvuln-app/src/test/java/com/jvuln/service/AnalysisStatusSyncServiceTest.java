package com.jvuln.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.StageRecordRepository;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.entity.CveTask;
import com.jvuln.store.entity.StageRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AnalysisStatusSyncServiceTest {
    private static final String CVE = "CVE-2021-21350";
    @TempDir
    Path root;
    private final StageRecordRepository repository = mock(StageRecordRepository.class);
    private final Map<Integer, StageRecord> records = new LinkedHashMap<>();

    @Test
    void unverifiedStageFourInvalidatesAnExistingDownstreamReport() throws Exception {
        WorkspaceManager workspace = completeWorkspace();
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("poc", Collections.singletonMap("status", "unverified"));
        failed.put("failureReason", "PoC produced no execution evidence.");
        workspace.writeStageData(CVE, 4, failed);
        CveTask task = task();

        Map<String, Object> result = new AnalysisStatusSyncService(repository, workspace).sync(CVE, task);

        assertEquals(CveTask.TaskStatus.FAILED, task.getStatus());
        assertEquals(4, task.getCurrentStage());
        assertEquals(3, result.get("syncedToStage"));
        assertEquals(StageRecord.StageStatus.COMPLETED, records.get(3).getStatus());
        assertEquals(StageRecord.StageStatus.FAILED, records.get(4).getStatus());
        assertEquals("PoC produced no execution evidence.", records.get(4).getErrorMsg());
        assertEquals(StageRecord.StageStatus.SKIPPED, records.get(5).getStatus());
        assertTrue(records.get(5).getErrorMsg().contains("upstream stage 4"));
        assertTrue(workspace.isStageComplete(CVE, 5), "Retain the original report evidence on disk");
    }

    @Test
    void invalidatedReportCannotBeReacceptedAfterStageFourBecomesValid() throws Exception {
        WorkspaceManager workspace = completeWorkspace();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("status", "invalidated");
        report.put("failureReason", "Report was generated from an incorrect PoC verdict.");
        workspace.writeStageData(CVE, 5, report);
        CveTask task = task();

        Map<String, Object> result = new AnalysisStatusSyncService(repository, workspace).sync(CVE, task);

        assertEquals(CveTask.TaskStatus.FAILED, task.getStatus());
        assertEquals(5, task.getCurrentStage());
        assertEquals(4, result.get("syncedToStage"));
        assertEquals(StageRecord.StageStatus.FAILED, records.get(5).getStatus());
    }

    @Test
    void validCompletedPipelineRemainsCompleted() throws Exception {
        WorkspaceManager workspace = completeWorkspace();
        CveTask task = task();
        new AnalysisStatusSyncService(repository, workspace).sync(CVE, task);
        assertEquals(CveTask.TaskStatus.COMPLETED, task.getStatus());
        assertEquals(5, task.getCurrentStage());
        assertEquals(StageRecord.StageStatus.COMPLETED, records.get(5).getStatus());
    }

    private WorkspaceManager completeWorkspace() throws Exception {
        WorkspaceManager workspace = new WorkspaceManager(root.toString(), new ObjectMapper());
        workspace.initCveWorkspace(CVE);
        for (int stage = 1; stage <= 5; stage++) {
            workspace.writeStageData(CVE, stage, Collections.emptyMap());
            StageRecord record = new StageRecord();
            record.setCveId(CVE);
            record.setStageNum(stage);
            record.setStatus(StageRecord.StageStatus.COMPLETED);
            records.put(stage, record);
            when(repository.findByCveIdAndStageNum(CVE, stage)).thenReturn(Optional.of(record));
        }
        return workspace;
    }

    private CveTask task() {
        CveTask task = new CveTask();
        task.setCveId(CVE);
        task.setStatus(CveTask.TaskStatus.COMPLETED);
        task.setCurrentStage(5);
        return task;
    }
}
