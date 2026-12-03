package com.jvuln.util;

import java.util.List;
import java.util.regex.Pattern;

public final class MavenVersionUtils {
    private static final Pattern NUMERIC_VERSION = Pattern.compile("\\d+(?:\\.\\d+)*");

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
}
