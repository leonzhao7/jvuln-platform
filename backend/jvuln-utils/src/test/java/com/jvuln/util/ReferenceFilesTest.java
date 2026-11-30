package com.jvuln.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceFilesTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"references", "references/poc-exp"})
    void rejectsReferenceDirectoriesThatResolveOutsideTheWorkspace(String link) throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("cve"));
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        if (link.contains("/")) Files.createDirectory(root.resolve("references"));
        Files.createSymbolicLink(root.resolve(link), outside);

        assertThrows(SecurityException.class, () -> ReferenceFiles.writeMarkdown(root,
                "https://example.org/poc", "PoC", "evidence"));

        try (Stream<Path> files = Files.list(outside)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void doesNotRecreateADeletedWorkspace() {
        Path deleted = tempDir.resolve("deleted");

        assertThrows(IOException.class, () -> ReferenceFiles.writeMarkdown(deleted,
                "https://example.org/poc", "PoC", "evidence"));
        assertFalse(Files.exists(deleted));
    }
}
