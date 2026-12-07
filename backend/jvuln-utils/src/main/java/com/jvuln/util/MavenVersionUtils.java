package com.jvuln.util;

import java.util.List;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.regex.Matcher;
import org.apache.maven.artifact.versioning.ComparableVersion;

public final class MavenVersionUtils {
    private static final Pattern NUMERIC_VERSION = Pattern.compile("\\d+(?:\\.\\d+)*");
    private static final Pattern VERSION_PREFIX = Pattern.compile("^(\\d+(?:\\.\\d+)*)");
    private static final Pattern PRERELEASE = Pattern.compile(
            "(?i).*(?:alpha|beta|snapshot|milestone|preview|(?:[._-]|\\d)(?:rc|cr|ea|m|a|b)\\d*).*");

    private MavenVersionUtils() {
    }

    /**
     * Resolve an unqualified version to a published .Final release. Exact matches
     * take priority; unknown versions and explicit qualifiers remain unchanged.
     */
    public static String resolveVersion(String requestedVersion, List<String> publishedVersions) {
        if (requestedVersion == null) return null;
        String version = requestedVersion.trim();
        if (publishedVersions == null || publishedVersions.contains(version)
                || !NUMERIC_VERSION.matcher(version).matches()) {
            return version;
        }
        String finalVersion = version + ".Final";
        return publishedVersions.contains(finalVersion) ? finalVersion : version;
    }

    public static int compare(String left, String right) {
        return new ComparableVersion(left).compareTo(new ComparableVersion(right));
    }

    /** The closest stable published version below the fix in the same maintenance branch. */
    public static String previousReleaseInBranch(String fixed, List<String> published) {
        if (fixed == null || published == null || published.isEmpty()) return null;
        String branch = maintenanceBranch(fixed);
        if (branch == null) return null;
        List<String> sorted = new ArrayList<>(published);
        sorted.sort(MavenVersionUtils::compare);
        for (int i = sorted.size() - 1; i >= 0; i--) {
            String version = sorted.get(i);
            if (branch.equals(maintenanceBranch(version)) && compare(version, fixed) < 0
                    && !PRERELEASE.matcher(version).matches()) return version;
        }
        return null;
    }

    private static String maintenanceBranch(String version) {
        Matcher prefix = VERSION_PREFIX.matcher(version);
        if (!prefix.find()) return null;
        String[] numbers = prefix.group(1).split("\\.");
        return numbers.length >= 3 ? numbers[0] + "." + numbers[1] : numbers.length == 2 ? numbers[0] : "";
    }

    /** Selects an actual published predecessor, honoring an advisory's inclusive/exclusive upper bound. */
    public static String previousRelease(String fixed, List<String> published, String affectedTo) {
        String bound = fixed;
        boolean inclusive = false;
        if (affectedTo != null && !affectedTo.trim().isEmpty()) {
            String raw = affectedTo.trim();
            inclusive = !raw.startsWith("<") || raw.startsWith("<=");
            String version = raw.replaceFirst("^<=?\\s*", "").trim();
            if (version.matches("[0-9][A-Za-z0-9._+-]*")) {
                bound = resolveVersion(version, published);
            } else {
                inclusive = false;
            }
        }
        List<String> sorted = new ArrayList<>(published);
        sorted.sort(MavenVersionUtils::compare);
        for (int i = sorted.size() - 1; i >= 0; i--) {
            String version = sorted.get(i);
            int comparison = compare(version, bound);
            if (compare(version, fixed) < 0 && (comparison < 0 || inclusive && comparison == 0)
                    && !version.toLowerCase(java.util.Locale.ROOT).matches(".*(?:alpha|beta|rc|snapshot|milestone).*")) {
                return version;
            }
        }
        return null;
    }
}
