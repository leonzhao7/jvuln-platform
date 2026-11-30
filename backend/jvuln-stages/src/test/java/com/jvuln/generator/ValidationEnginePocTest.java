package com.jvuln.generator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ValidationEnginePocTest {
    @TempDir
    Path workspace;
    private final ValidationEngine engine = new ValidationEngine(null);

    @Test
    void uncalledFailureFunctionAndNoopReproduceTheReportedFalsePositive() throws Exception {
        String stub = "#!/bin/bash\n# FOR AUTHORIZED SECURITY EDUCATION ONLY\nset -euo pipefail\n"
                + "MARKER='poc/unused-marker'\n"
                + "fail() {\n  echo '##JV-STEP side=server phase=verify label=Failure'\n"
                + "  echo \"$*\"\n  exit 1\n}\nrm -f \"$MARKER\"\n"
                + "# ---------------------------------------------------------------- startup\n## noop\n";
        ValidationResult result = runPoc(stub);
        assertEquals(Integer.valueOf(0), result.pocExitCode);
        assertFalse(result.pocExecutionOk);
        assertFalse(result.pocVerified);
        assertTrue(result.pocSteps.isEmpty());
        assertFalse(result.pocMessage.isEmpty());
        assertTrue(result.pocMessage.contains("no structured execution evidence"));
    }

    @Test
    void printedSuccessAndEmptyTimelineBodiesCannotVerifyAPoc() throws Exception {
        ValidationResult result = runPoc("#!/bin/bash\nprintf 'success\\n'\n");
        assertFalse(result.pocExecutionOk);
        assertFalse(result.pocVerified);
        result = runPoc("#!/bin/bash\n"
                + "echo '##JV-STEP side=server phase=startup label=Ready'\n"
                + "echo '##JV-STEP side=client phase=request label=Request'\n"
                + "echo '##JV-STEP side=server phase=response label=Response'\n"
                + "echo '##JV-STEP side=server phase=verify label=Success'\n");
        assertEquals(4, result.pocSteps.size());
        assertFalse(result.pocExecutionOk);
        assertFalse(result.pocVerified);
    }

    @Test
    void failedExecutionKeepsItsRealStepsForTheUi() throws Exception {
        ValidationResult result = runPoc("#!/bin/bash\n"
                + "echo '##JV-STEP side=server phase=startup label=Startup failed'\n"
                + "echo 'Connection refused'\nexit 1\n");
        assertEquals(Integer.valueOf(1), result.pocExitCode);
        assertFalse(result.pocExecutionOk);
        assertEquals(1, result.pocSteps.size());
        assertEquals("Connection refused", result.pocSteps.get(0).body);
        assertTrue(result.pocMessage.contains("exit code 1"));
    }

    @Test
    void completePrintedTimelineIsOnlyExecutionReadinessAndStillNeedsReview() throws Exception {
        ValidationResult result = runPoc(timelineScript());
        assertTrue(result.pocExecutionOk, result.pocMessage);
        assertFalse(result.pocVerified, "Printed observations alone do not establish CVE-specific impact");
        assertEquals(4, result.pocSteps.size());
    }

    @Test
    void outputTruncationCannotHideIncompleteEarlierExecution() throws Exception {
        String large = "#!/bin/bash\nprintf '%70000s' ''\necho\n" + timelineScript();
        ValidationResult result = runPoc(large);
        assertTrue(result.pocOutputTruncated);
        assertEquals(4, result.pocSteps.size());
        assertFalse(result.pocExecutionOk);
        assertFalse(result.pocVerified);
        assertTrue(result.pocMessage.contains("truncated"));
    }

    @Test
    void missingScriptIsUnverifiedWithAnExplicitGap() {
        ValidationResult result = engine.validatePoc(new AgentContext(workspace, null));
        assertNull(result.pocExitCode);
        assertFalse(result.pocExecutionOk);
        assertFalse(result.pocVerified);
        assertTrue(result.pocMessage.contains("not found"));
        assertFalse(result.pocEvidenceGaps.isEmpty());
    }

    private ValidationResult runPoc(String script) throws Exception {
        Path path = workspace.resolve("poc/exploit.sh");
        Files.createDirectories(path.getParent());
        Files.write(path, script.getBytes(StandardCharsets.UTF_8));
        AgentContext ctx = new AgentContext(workspace, null);
        ValidationResult result = engine.validatePoc(ctx);
        assertEquals(1, ctx.commandHistory.size());
        return result;
    }

    private String timelineScript() {
        return "#!/bin/bash\ncat <<'EVIDENCE'\n"
                + "##JV-STEP side=server phase=startup label=Server ready\nHTTP 200\n"
                + "##JV-STEP side=client phase=request label=Send payload\nPOST /probe token=run-42\n"
                + "##JV-STEP side=server phase=response label=Observed response\nHTTP 200 run-42\n"
                + "##JV-STEP side=server phase=verify label=Check effect\nMarker contains run-42\nEVIDENCE\n";
    }
}
