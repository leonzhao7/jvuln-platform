package com.jvuln.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Extracts complete Java sources and build metadata from source JARs or repository ZIPs. */
public final class SourceArchives {
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 512L * 1024 * 1024;
    private static final int MAX_FILES = 50000;
    private SourceArchives() {}

    public static int extract(byte[] archive, Path destination, boolean stripRoot) throws IOException {
        if (archive == null || archive.length == 0) throw new IOException("Source archive is empty");
        Files.createDirectories(destination);
        // ZipInputStream alone accepts a truncated archive with a missing central directory.
        Path completeArchive = Files.createTempFile(destination.getParent(), ".source-archive-", ".zip");
        try {
            Files.write(completeArchive, archive);
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(completeArchive.toFile())) {
                if (zip.size() == 0) throw new IOException("Source archive is empty");
            }
        } finally {
            Files.deleteIfExists(completeArchive);
        }
        Set<Path> names = new HashSet<>();
        long total = 0;
        int javaFiles = 0;
        String archiveRoot = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.matches("^[A-Za-z]:.*")
                        || java.util.Arrays.asList(name.split("/")).contains("..")) {
                    throw new IOException("Unsafe source archive path: " + name);
                }
                if (stripRoot) {
                    int slash = name.indexOf('/');
                    if (slash < 0) throw new IOException("Repository archive has no root directory");
                    String root = name.substring(0, slash);
                    if (archiveRoot == null) archiveRoot = root;
                    if (!archiveRoot.equals(root)) throw new IOException("Repository archive has multiple roots");
                    name = name.substring(slash + 1);
                }
                if (entry.isDirectory() || name.isEmpty()) continue;
                if (!name.endsWith(".java") && !name.endsWith("pom.xml")
                        && !name.endsWith(".gradle") && !name.endsWith(".gradle.kts")) continue;
                Path target = destination.resolve(name).normalize();
                if (!target.startsWith(destination) || !names.add(target)) {
                    throw new IOException("Invalid or duplicate source archive path: " + name);
                }
                if (names.size() > MAX_FILES) throw new IOException("Source archive has too many files");
                byte[] content = BoundedInput.read(zip, MAX_FILE_BYTES, entry.getSize());
                total += content.length;
                if (total > MAX_TOTAL_BYTES) throw new IOException("Expanded source archive exceeds limit");
                Files.createDirectories(target.getParent());
                Files.write(target, content);
                if (name.endsWith(".java")) javaFiles++;
            }
        }
        if (javaFiles == 0) throw new IOException("Source archive contains no Java source files");
        return javaFiles;
    }
}
