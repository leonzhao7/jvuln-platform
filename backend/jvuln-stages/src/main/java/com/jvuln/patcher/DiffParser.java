package com.jvuln.patcher;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import com.jvuln.patcher.analyzer.JavaFileChange;
import org.eclipse.jgit.patch.Patch;
import org.eclipse.jgit.patch.FileHeader;
import org.eclipse.jgit.patch.HunkHeader;

public class DiffParser {

    private static final Pattern FILE_HEADER = Pattern.compile("^diff --git a/(.*) b/(.*)$", Pattern.MULTILINE);
    private static final Pattern OLD_FILE_HEADER = Pattern.compile("^---\\s+(.*)$", Pattern.MULTILINE);
    private static final Pattern NEW_FILE_HEADER = Pattern.compile("^\\+\\+\\+\\s+(.*)$", Pattern.MULTILINE);
    private static final Pattern JAVA_METHOD = Pattern.compile(
            "(public|protected|private|static|\\s)+(\\w+\\s+)+\\w+\\s*\\([^)]*\\)");

    public static List<PatchInfo.FileDiff> parse(String rawDiff) {
        List<PatchInfo.FileDiff> diffs = new ArrayList<>();
        if (rawDiff == null || rawDiff.trim().isEmpty()) return diffs;

        String[] sections = rawDiff.split("(?=diff --git)");
        for (String section : sections) {
            if (section.trim().isEmpty()) continue;

            Matcher fileMatcher = FILE_HEADER.matcher(section);
            if (!fileMatcher.find()) continue;

            String filePath = fileMatcher.group(2);
            if (!filePath.endsWith(".java")) continue;
            String changeType = detectChangeType(section);

            List<String> added = new ArrayList<>();
            List<String> removed = new ArrayList<>();

            for (String line : section.split("\n")) {
                if (line.startsWith("+") && !line.startsWith("+++")) {
                    added.add(line.substring(1));
                } else if (line.startsWith("-") && !line.startsWith("---")) {
                    removed.add(line.substring(1));
                }
            }

            List<PatchInfo.MethodChange> methods = extractMethodChanges(section);

            diffs.add(new PatchInfo.FileDiff(filePath, changeType, section, added, removed, methods));
        }
        return diffs;
    }

    /** Diff line coordinates are only used to locate AST nodes, never to invent call edges. */
    public static List<JavaFileChange> javaChanges(String rawDiff) throws java.io.IOException {
        Patch patch = new Patch();
        patch.parse(new ByteArrayInputStream(rawDiff.getBytes(StandardCharsets.UTF_8)));
        List<JavaFileChange> changes = new ArrayList<>();
        for (FileHeader file : patch.getFiles()) {
            String oldPath = file.getOldPath(), newPath = file.getNewPath();
            String path = "/dev/null".equals(newPath) ? oldPath : newPath;
            if (!path.endsWith(".java")) continue;
            String section = new String(file.getBuffer(), file.getStartOffset(), file.getEndOffset() - file.getStartOffset(), StandardCharsets.UTF_8);
            String type = "/dev/null".equals(oldPath) ? "added" : "/dev/null".equals(newPath) ? "deleted" : "modified";
            StringBuilder removed = new StringBuilder(), added = new StringBuilder();
            JavaFileChange change = new JavaFileChange(path, type, section, "", "", new LinkedHashSet<>());
            change.beforePath = oldPath;
            change.afterPath = newPath;
            for (HunkHeader hunk : file.getHunks()) {
                int before = hunk.getOldImage().getStartLine(), after = hunk.getNewStartLine();
                String text = new String(hunk.getBuffer(), hunk.getStartOffset(), hunk.getEndOffset() - hunk.getStartOffset(), StandardCharsets.UTF_8);
                for (String line : text.split("\n")) {
                    if (line.startsWith("@@") || line.isEmpty() || line.startsWith("\\")) continue;
                    char prefix = line.charAt(0);
                    if (prefix == '-') { change.beforeLines.add(before++); removed.append(line.substring(1)).append('\n'); }
                    else if (prefix == '+') { change.afterLines.add(after++); added.append(line.substring(1)).append('\n'); }
                    else if (prefix == ' ') { before++; after++; }
                }
            }
            JavaFileChange populated = new JavaFileChange(path, type, section, removed.toString(), added.toString(), change.methodNames);
            populated.beforePath = oldPath;
            populated.afterPath = newPath;
            populated.beforeLines.addAll(change.beforeLines);
            populated.afterLines.addAll(change.afterLines);
            changes.add(populated);
        }
        return changes;
    }

    private static String detectChangeType(String section) {
        Matcher oldMatcher = OLD_FILE_HEADER.matcher(section);
        Matcher newMatcher = NEW_FILE_HEADER.matcher(section);
        String oldPath = oldMatcher.find() ? oldMatcher.group(1).trim() : "";
        String newPath = newMatcher.find() ? newMatcher.group(1).trim() : "";
        if ("/dev/null".equals(oldPath)) {
            return "added";
        }
        if ("/dev/null".equals(newPath)) {
            return "deleted";
        }
        return "modified";
    }

    private static List<PatchInfo.MethodChange> extractMethodChanges(String section) {
        List<PatchInfo.MethodChange> changes = new ArrayList<>();
        Pattern hunkHeader = Pattern.compile("^@@.*@@\\s*(.*)$", Pattern.MULTILINE);
        Matcher hunk = hunkHeader.matcher(section);

        while (hunk.find()) {
            String context = hunk.group(1).trim();
            Matcher methodMatcher = JAVA_METHOD.matcher(context);
            if (methodMatcher.find()) {
                changes.add(new PatchInfo.MethodChange(
                        context, "modified", "", ""
                ));
            }
        }
        return changes;
    }
}
