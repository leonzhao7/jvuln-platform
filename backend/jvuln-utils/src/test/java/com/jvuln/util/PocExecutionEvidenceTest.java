package com.jvuln.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PocExecutionEvidenceTest {
    private static final String TIMELINE =
            "##JV-STEP side=server phase=startup label=Server ready\nHTTP 200\n"
            + "##JV-STEP side=client phase=request label=Send payload\nPOST /probe token=run-42\n"
            + "##JV-STEP side=server phase=response label=Observed response\nHTTP 200 run-42\n"
            + "##JV-STEP side=server phase=verify label=Check effect\nMarker contains run-42\n";

    @Test
    void emptyAndUninstrumentedOutputNeverPassesEvenWithExitZero() {
        for (String output : Arrays.asList(null, "", " \n", "success", "# ##JV-STEP side=server phase=verify label=proof")) {
            assertFalse(PocExecutionEvidence.missingEvidence(0, PocStep.parse(output)).isEmpty());
            assertTrue(PocStep.parse(output).isEmpty());
        }
    }

    @Test
    void labelsWithoutObservedBodiesDoNotCountAsEvidence() {
        String headers = TIMELINE.replace("HTTP 200\n", "").replace("POST /probe token=run-42\n", "")
                .replace("HTTP 200 run-42\n", "").replace("Marker contains run-42\n", "");
        List<PocStep> steps = PocStep.parse(headers);
        assertEquals(4, steps.size());
        assertTrue(PocExecutionEvidence.missingEvidence(0, steps).stream().anyMatch(gap -> gap.contains("bodies")));
    }

    @Test
    void everyPhaseMustBePresentWithAnObservedRequestResponseBeforeVerification() {
        for (String phase : Arrays.asList("startup", "request", "response", "verify")) {
            List<PocStep> incomplete = new ArrayList<>(PocStep.parse(TIMELINE));
            incomplete.removeIf(step -> phase.equals(step.phase));
            assertFalse(PocExecutionEvidence.missingEvidence(0, incomplete).isEmpty(), phase);
        }
        List<PocStep> reversed = new ArrayList<>(PocStep.parse(TIMELINE));
        Collections.reverse(reversed);
        assertFalse(PocExecutionEvidence.missingEvidence(0, reversed).isEmpty());
        assertFalse(PocExecutionEvidence.missingEvidence(0,
                PocStep.parse(TIMELINE.replace("side=server phase=response", "side=client phase=response"))).isEmpty());
        assertFalse(PocExecutionEvidence.missingEvidence(0,
                PocStep.parse(TIMELINE.replace("phase=verify", "phase=unknown"))).isEmpty());
    }

    @Test
    void eachRequestNeedsItsResponseAndTheFinalExchangeNeedsVerification() {
        List<PocStep> complete = PocStep.parse(TIMELINE);
        complete.add(2, complete.get(1));
        assertFalse(PocExecutionEvidence.missingEvidence(0, complete).isEmpty());
        complete = PocStep.parse(TIMELINE);
        complete.add(complete.get(1));
        assertFalse(PocExecutionEvidence.missingEvidence(0, complete).isEmpty());

        List<PocStep> multiRequest = PocStep.parse(TIMELINE);
        multiRequest.add(3, multiRequest.get(1));
        multiRequest.add(4, multiRequest.get(2));
        assertTrue(PocExecutionEvidence.missingEvidence(0, multiRequest).isEmpty());
    }

    @Test
    void completedExecutionStillNeedsZeroExitAndUntruncatedEvidence() {
        List<PocStep> steps = PocStep.parse(TIMELINE);
        assertTrue(PocExecutionEvidence.missingEvidence(0, steps).isEmpty());
        assertFalse(PocExecutionEvidence.missingEvidence(null, steps).isEmpty());
        assertFalse(PocExecutionEvidence.missingEvidence(1, steps).isEmpty());
        assertFalse(PocExecutionEvidence.missingEvidence(124, steps).isEmpty());
        assertFalse(PocExecutionEvidence.missingEvidence(0, steps, true).isEmpty());
    }

    @Test
    void timelineRoundTripPreservesObservedBodiesAndSupportsCrLf() {
        List<PocStep> steps = PocStep.parse("Unstructured preamble\r\n" + TIMELINE.replace("\n", "\r\n"));
        assertEquals(4, steps.size());
        assertTrue(PocExecutionEvidence.missingEvidence(0, steps).isEmpty());
        List<PocStep> restored = PocStep.fromJson(new ObjectMapper().valueToTree(PocStep.toMaps(steps)));
        assertEquals(PocStep.toMaps(steps), PocStep.toMaps(restored));
        assertEquals("Check effect", restored.get(3).label);
        assertEquals("Marker contains run-42", restored.get(3).body);
    }
}
