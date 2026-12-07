package com.jvuln.util;

import org.eclipse.jgit.diff.*;
import org.eclipse.jgit.util.QuotedString;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/** Generates a coordinate-preserving Git-style diff between complete source snapshots. */
public final class JavaSourceDiff {
    private JavaSourceDiff() {}

    public static String between(Path before, Path after) throws IOException {
        Map<String, Path> oldFiles = files(before), newFiles = files(after);
        Set<String> paths = new TreeSet<>(oldFiles.keySet());
        paths.addAll(newFiles.keySet());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DiffAlgorithm algorithm = DiffAlgorithm.getAlgorithm(DiffAlgorithm.SupportedAlgorithm.HISTOGRAM);
        try (DiffFormatter formatter = new DiffFormatter(output)) {
            formatter.setContext(3);
            for (String path : paths) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Source diff cancelled");
                byte[] oldBytes = oldFiles.containsKey(path) ? Files.readAllBytes(oldFiles.get(path)) : new byte[0];
                byte[] newBytes = newFiles.containsKey(path) ? Files.readAllBytes(newFiles.get(path)) : new byte[0];
                if (Arrays.equals(oldBytes, newBytes)) continue;
                String oldPath = QuotedString.GIT_PATH.quote("a/" + path), newPath = QuotedString.GIT_PATH.quote("b/" + path);
                String header = "diff --git " + oldPath + " " + newPath + "\n";
                if (!oldFiles.containsKey(path)) header += "new file mode 100644\n";
                if (!newFiles.containsKey(path)) header += "deleted file mode 100644\n";
                header += "--- " + (oldFiles.containsKey(path) ? oldPath : "/dev/null") + "\n";
                header += "+++ " + (newFiles.containsKey(path) ? newPath : "/dev/null") + "\n";
                output.write(header.getBytes(StandardCharsets.UTF_8));
                RawText oldText = new RawText(oldBytes), newText = new RawText(newBytes);
                formatter.format(algorithm.diff(RawTextComparator.DEFAULT, oldText, newText), oldText, newText);
            }
            formatter.flush();
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static Map<String, Path> files(Path root) throws IOException {
        Map<String, Path> files = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".java"))
                    .forEach(p -> files.put(root.relativize(p).toString().replace('\\', '/'), p));
        }
        return files;
    }
}
