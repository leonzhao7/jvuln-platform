package com.jvuln.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Saves complete reference material while callers embed only a bounded preview. */
public final class ReferenceFiles {

    private ReferenceFiles() {
    }

    public static String writeMarkdown(Path cveRoot, String url, String title,
                                       String markdown) throws IOException {
        return writeMarkdown(cveRoot, url, title, markdown, "");
    }

    public static String writeFullPage(Path cveRoot, String url, String title,
                                       String content, String source, String contentType) throws IOException {
        String extension = ValueUtils.text(contentType).toLowerCase(Locale.ROOT).contains("html")
                ? ".source.html" : ".source.txt";
        String sourcePath = write(cveRoot, url, extension, ValueUtils.text(source));
        return writeMarkdown(cveRoot, url, title, content, sourcePath);
    }

    private static String writeMarkdown(Path cveRoot, String url, String title,
                                        String markdown, String sourcePath) throws IOException {
        String header = "<!-- PoC/EXP source: " + comment(url) + " -->\n"
                + "<!-- Title: " + comment(title) + " -->\n";
        if (!sourcePath.isEmpty()) {
            header += "<!-- Complete downloaded source: " + sourcePath + " -->\n";
        }
        return write(cveRoot, url, ".md", header + "\n" + ValueUtils.text(markdown));
    }

    private static String write(Path cveRoot, String url, String extension,
                                String content) throws IOException {
        Path root = cveRoot.toRealPath();
        Files.createDirectories(root.resolve("references"));
        Path references = SafePathResolver.resolveExistingUnder(root, "references");
        Files.createDirectories(references.resolve("poc-exp"));
        Path directory = SafePathResolver.resolveExistingUnder(root, "references/poc-exp");
        Path target = directory.resolve(ContentHash.sha256(url).substring(0, 16) + extension);
        AtomicFiles.write(target, content.getBytes(StandardCharsets.UTF_8));
        return "references/poc-exp/" + target.getFileName();
    }

    private static String comment(String value) {
        return Utf8Text.flat(value).replace("--", "&#45;&#45;");
    }
}
