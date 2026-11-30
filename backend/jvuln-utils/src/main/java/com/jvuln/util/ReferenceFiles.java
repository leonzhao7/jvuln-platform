package com.jvuln.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Writes reference Markdown to a directory confined to its workspace. */
public final class ReferenceFiles {

    private ReferenceFiles() {
    }

    public static String writeMarkdown(Path cveRoot, String url, String title,
                                       String markdown) throws IOException {
        Path root = cveRoot.toRealPath();
        Path references = ensureDirectory(root, "references");
        Path directory = ensureDirectory(references, "poc-exp");
        Path target = directory.resolve(ContentHash.sha256(url).substring(0, 16) + ".md");
        String header = "<!-- PoC/EXP source: " + comment(url) + " -->\n"
                + "<!-- Title: " + comment(title) + " -->\n\n";
        AtomicFiles.write(target, (header + ValueUtils.text(markdown)).getBytes(StandardCharsets.UTF_8));
        return "references/poc-exp/" + target.getFileName();
    }

    private static Path ensureDirectory(Path root, String name) throws IOException {
        Path candidate = root.resolve(name);
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectory(candidate);
            } catch (FileAlreadyExistsException ignored) {
                // Another writer created it first. Validate where it resolves below.
            }
        }
        Path directory = SafePathResolver.resolveExistingUnder(root, name);
        if (!Files.isDirectory(directory)) throw new IOException("Reference path is not a directory");
        return directory;
    }

    private static String comment(String value) {
        return Utf8Text.flat(value).replace("--", "&#45;&#45;");
    }
}
