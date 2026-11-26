package com.jvuln.util;

import com.jvuln.store.entity.JavaProfile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class JavaProfileUtils {
    private static final Pattern EMPTY_JAVA_VERSION = Pattern.compile(
            "<java\\.version\\s*/>|<java\\.version>\\s*(?:null\\s*)?</java\\.version>");

    private JavaProfileUtils() {
    }

    public static String resolveMavenJavaVersion(JavaProfile profile) {
        String configured = ValueUtils.text(profile.getMavenJavaVersion()).trim();
        if (!configured.isEmpty()) {
            return configured;
        }
        String javaVersion = ValueUtils.text(profile.getJavaVersion()).trim();
        if (javaVersion.isEmpty()) {
            throw new IllegalArgumentException("Java profile requires javaVersion or mavenJavaVersion");
        }
        return "8".equals(javaVersion) ? "1.8" : javaVersion;
    }

    /** Repairs empty values left by older skeletons without replacing the rest of the POM. */
    public static boolean fillEmptyMavenJavaVersion(Path pom, JavaProfile profile) throws IOException {
        String content = new String(Files.readAllBytes(pom), StandardCharsets.UTF_8);
        Matcher matcher = EMPTY_JAVA_VERSION.matcher(content);
        if (!matcher.find()) {
            return false;
        }
        String replacement = "<java.version>" + resolveMavenJavaVersion(profile) + "</java.version>";
        Files.write(pom, matcher.replaceAll(Matcher.quoteReplacement(replacement)).getBytes(StandardCharsets.UTF_8));
        return true;
    }
}
