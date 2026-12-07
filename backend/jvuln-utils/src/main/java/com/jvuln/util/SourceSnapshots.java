package com.jvuln.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.store.model.SourceSnapshotPair;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Source retention shared by automated and manually uploaded Stage 4 reproductions. */
public final class SourceSnapshots {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private SourceSnapshots() {}

    public static SourceSnapshotPair persist(Path workspace, SourceArchivePair archives) throws IOException {
        Path root = SafePathResolver.createDirectoriesUnder(workspace, "patches/source");
        Path snapshot = root.resolve(UUID.randomUUID().toString());
        Path before = snapshot.resolve("before"), after = snapshot.resolve("after");
        boolean complete = false;
        try {
            int beforeCount = SourceArchives.extract(archives.before.bytes, before, archives.before.stripRoot);
            int afterCount = SourceArchives.extract(archives.after.bytes, after, archives.after.stripRoot);
            SourceSnapshotPair pair = new SourceSnapshotPair(before, after, archives, beforeCount, afterCount);
            AtomicFiles.write(manifest(workspace), MAPPER.writeValueAsBytes(pair.metadata(workspace)));
            complete = true;
            return pair;
        } finally {
            // A failed download never replaces or deletes sources retained by an earlier attempt.
            if (!complete) FileTrees.delete(snapshot);
        }
    }

    public static Path manifest(Path workspace) {
        return workspace.resolve("patches/source-manifest.json");
    }

    /** Published source coordinates/versions take precedence over incomplete Stage 1 hints. */
    public static ObjectNode alignIntelligence(Object intelligence, Object stage2) {
        JsonNode original = MAPPER.valueToTree(intelligence);
        ObjectNode out = original != null && original.isObject() ? ((ObjectNode) original).deepCopy() : MAPPER.createObjectNode();
        JsonNode patch = MAPPER.valueToTree(stage2);
        JsonNode sources = patch == null ? MAPPER.createObjectNode() : patch.path("sourceSnapshots");
        String group = sources.path("groupId").asText(""), artifact = sources.path("artifactId").asText("");
        if (!group.isEmpty() && !artifact.isEmpty()) {
            ObjectNode coordinate = MAPPER.createObjectNode();
            coordinate.put("groupId", group); coordinate.put("artifactId", artifact); out.set("artifact", coordinate);
        }
        String before = sources.path("before").path("version").asText("");
        String after = sources.path("after").path("version").asText("");
        if (!before.isEmpty()) {
            ObjectNode affected = out.path("affectedVersions").isObject()
                    ? ((ObjectNode) out.path("affectedVersions")).deepCopy() : MAPPER.createObjectNode();
            affected.put("to", before); out.set("affectedVersions", affected);
        }
        if (!after.isEmpty()) out.put("fixedVersion", after);
        return out;
    }

    public static boolean retained(Path workspace) throws IOException {
        if (!Files.isRegularFile(manifest(workspace))) return false;
        JsonNode data = MAPPER.readTree(manifest(workspace).toFile());
        if (data == null || !data.isObject()) return false;
        if (!"retained".equals(data.path("state").asText())) return false;
        for (String side : new String[]{"before", "after"}) {
            String relative = data.path(side).path("path").asText("");
            Path path = workspace.resolve(relative).normalize();
            if (relative.isEmpty() || !path.startsWith(workspace.resolve("patches/source"))
                    || !Files.isDirectory(path)) return false;
            Path real = SafePathResolver.resolveExistingUnder(workspace.resolve("patches/source"),
                    workspace.resolve("patches/source").relativize(path).toString());
            try (java.util.stream.Stream<Path> files = Files.walk(real)) {
                long count = files.filter(Files::isRegularFile).filter(file -> file.toString().endsWith(".java")).count();
                if (count == 0 || count != data.path(side).path("javaFileCount").asLong()) return false;
            }
        }
        return true;
    }

    public static boolean releaseAfterVerifiedReproduction(Path workspace, Object output) throws IOException {
        JsonNode root = MAPPER.valueToTree(output);
        if (root == null) return false;
        JsonNode validation = root.path("validation");
        JsonNode review = root.path("verification");
        if (!"verified".equals(review.path("verdict").asText())
                || !"verified".equals(review.path("pocStatus").asText())
                || review.path("reason").asText().trim().isEmpty()
                || review.path("matchedSignals").size() == 0
                || review.path("missingEvidence").size() != 0
                || review.path("falsePositiveRisks").size() != 0) return false;
        if (!validation.path("compileOk").asBoolean() || !validation.path("startupOk").asBoolean()
                || !validation.path("pocExecutionOk").asBoolean() || !validation.path("pocVerified").asBoolean()
                || !"verified".equals(root.path("poc").path("status").asText())) return false;
        JsonNode code = validation.path("pocExitCode");
        Integer exitCode = code.isIntegralNumber() ? code.intValue() : null;
        if (!PocExecutionEvidence.missingEvidence(exitCode, PocStep.fromJson(validation.path("pocSteps")),
                validation.path("pocOutputTruncated").asBoolean()).isEmpty()) return false;
        if (!Files.isRegularFile(manifest(workspace))) return false;
        JsonNode saved = MAPPER.readTree(manifest(workspace).toFile());
        if (saved == null || !saved.isObject()) return false;
        ObjectNode metadata = (ObjectNode) saved;
        if (!"retained".equals(metadata.path("state").asText())) return false;
        FileTrees.delete(workspace.resolve("patches/source"));
        metadata.put("state", "deleted_after_verified_reproduction");
        AtomicFiles.write(manifest(workspace), MAPPER.writeValueAsBytes(metadata));
        return true;
    }
}
