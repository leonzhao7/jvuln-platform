package com.jvuln.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.store.model.SourceSnapshotPair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class SourceSnapshotsTest {
    @TempDir Path workspace;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void keepsBothSourceVersionsAndRejectsAOneSidedReplacement() throws Exception {
        SourceSnapshotPair existing = SourceSnapshots.persist(workspace, pair(zip("p/C.java", "class C {}"), zip("p/C.java", "class C { int n; }")));
        byte[] manifest = Files.readAllBytes(SourceSnapshots.manifest(workspace));
        assertTrue(SourceSnapshots.retained(workspace));
        assertThrows(Exception.class, () -> SourceSnapshots.persist(workspace, pair(zip("p/C.java", "class C {}"), new byte[0])));
        assertArrayEquals(manifest, Files.readAllBytes(SourceSnapshots.manifest(workspace)));
        assertTrue(Files.isRegularFile(existing.before.resolve("p/C.java")));
        assertTrue(Files.isRegularFile(existing.after.resolve("p/C.java")));
    }

    @Test void deletesSourcesOnlyAfterExecutionAndIndependentReviewAgree() throws Exception {
        SourceSnapshots.persist(workspace, pair(zip("p/C.java", "class C {}"), zip("p/C.java", "class C { int n; }")));
        ObjectNode output = verifiedOutput();
        output.with("verification").put("verdict", "unverified");
        assertFalse(SourceSnapshots.releaseAfterVerifiedReproduction(workspace, output));
        assertTrue(SourceSnapshots.retained(workspace));
        output.with("verification").put("verdict", "verified");
        assertTrue(SourceSnapshots.releaseAfterVerifiedReproduction(workspace, output));
        assertFalse(Files.exists(workspace.resolve("patches/source")));
        assertEquals("deleted_after_verified_reproduction", mapper.readTree(SourceSnapshots.manifest(workspace).toFile()).path("state").asText());
    }

    @Test void historicalClaimsWithoutACompletePocTimelineDoNotDeleteSources() throws Exception {
        SourceSnapshots.persist(workspace, pair(zip("C.java", "class C {}"), zip("C.java", "class C { int n; }")));
        ObjectNode output = verifiedOutput();
        output.with("validation").putArray("pocSteps");
        assertFalse(SourceSnapshots.releaseAfterVerifiedReproduction(workspace, output));
        assertTrue(SourceSnapshots.retained(workspace));
        output = verifiedOutput();
        output.with("validation").put("pocOutputTruncated", true);
        assertFalse(SourceSnapshots.releaseAfterVerifiedReproduction(workspace, output));
        assertTrue(SourceSnapshots.retained(workspace));
    }

    @Test void keepsEarlierAttemptsUntilAReproductionSucceeds() throws Exception {
        SourceSnapshotPair first = SourceSnapshots.persist(workspace, pair(zip("C.java", "class C {}"), zip("C.java", "class C { int n; }")));
        SourceSnapshotPair second = SourceSnapshots.persist(workspace, pair(zip("C.java", "class C { int n; }"), zip("C.java", "class C { int n = 1; }")));
        assertTrue(Files.exists(first.before));
        assertTrue(Files.exists(second.after));
        assertTrue(SourceSnapshots.releaseAfterVerifiedReproduction(workspace, verifiedOutput()));
        assertFalse(Files.exists(first.before));
        assertFalse(Files.exists(second.after));
    }

    @Test void rejectsUnsafeOrSourceFreeArchives() throws Exception {
        assertThrows(Exception.class, () -> SourceArchives.extract(zip("../escape.java", "class C {}"), workspace.resolve("unsafe"), false));
        assertFalse(Files.exists(workspace.resolve("escape.java")));
        assertThrows(Exception.class, () -> SourceArchives.extract(zip("README.md", "no sources"), workspace.resolve("empty"), false));
        byte[] complete = zip("C.java", "class C {}");
        assertThrows(Exception.class, () -> SourceArchives.extract(java.util.Arrays.copyOf(complete, complete.length - 12), workspace.resolve("truncated"), false));
    }

    @Test void alignsPublishedCoordinatesAndVersionsWithoutMutatingIntelligence() throws Exception {
        SourceSnapshotPair pair = SourceSnapshots.persist(workspace, pair(zip("C.java", "class C {}"), zip("C.java", "class C { int n; }")));
        ObjectNode original = mapper.createObjectNode().put("fixedVersion", "incorrect");
        ObjectNode patch = mapper.createObjectNode();
        patch.set("sourceSnapshots", mapper.valueToTree(pair.metadata(workspace)));
        ObjectNode aligned = SourceSnapshots.alignIntelligence(original, patch);
        assertEquals("1.1", aligned.path("fixedVersion").asText());
        assertEquals("1.0", aligned.path("affectedVersions").path("to").asText());
        assertEquals("demo", aligned.path("artifact").path("artifactId").asText());
        assertEquals("incorrect", original.path("fixedVersion").asText());
    }

    @Test void acceptsTheCollectedAtTimestampInRealIntelligenceObjects() {
        com.jvuln.store.model.CveIntelligence intelligence = new com.jvuln.store.model.CveIntelligence(
                "CVE-2026-12345", "description", null, "", null, null, "1.1", "",
                java.util.Collections.emptyList(), java.util.Collections.emptyList(), java.util.Collections.emptyList(),
                java.time.Instant.parse("2026-12-05T01:00:00Z"));
        assertEquals("2026-12-05T01:00:00Z", SourceSnapshots.alignIntelligence(intelligence, null).path("collectedAt").asText());
    }

    private SourceArchivePair pair(byte[] before, byte[] after) {
        return new SourceArchivePair("maven-versions", "org.demo", "demo",
                new SourceArchivePair.Archive("1.0", "1.0", "https://example.org/1.0.jar", before, false),
                new SourceArchivePair.Archive("1.1", "1.1", "https://example.org/1.1.jar", after, false));
    }

    private byte[] zip(String path, String content) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(path));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private ObjectNode verifiedOutput() {
        ObjectNode out = mapper.createObjectNode();
        out.putObject("poc").put("status", "verified");
        ObjectNode review = out.putObject("verification").put("verdict", "verified").put("pocStatus", "verified").put("reason", "CVE effect observed");
        review.putArray("matchedSignals").add("Observed unique effect");
        ObjectNode validation = out.putObject("validation").put("compileOk", true).put("startupOk", true)
                .put("pocExecutionOk", true).put("pocVerified", true).put("pocExitCode", 0);
        validation.set("pocSteps", mapper.valueToTree(PocStep.toMaps(PocStep.parse(
                "##JV-STEP side=server phase=startup label=Ready\nHTTP 200\n"
                + "##JV-STEP side=client phase=request label=Payload\nPOST /probe\n"
                + "##JV-STEP side=server phase=response label=Result\nHTTP 200 marker\n"
                + "##JV-STEP side=server phase=verify label=Effect\nUnique marker observed\n"))));
        return out;
    }
}
