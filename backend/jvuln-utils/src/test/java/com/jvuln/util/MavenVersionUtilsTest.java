package com.jvuln.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MavenVersionUtilsTest {
    @Test
    void resolvesMissingFinalSuffixFromPublishedVersions() {
        assertEquals("4.1.44.Final", MavenVersionUtils.resolveVersion(" 4.1.44 ",
                Arrays.asList("4.1.43.Final", "4.1.44.Final", "4.1.45.Final")));
    }

    @Test
    void prefersExactPublishedVersion() {
        assertEquals("4.1.44", MavenVersionUtils.resolveVersion("4.1.44",
                Arrays.asList("4.1.44.Final", "4.1.44")));
    }

    @Test
    void doesNotMatchOtherVersionsOrPrereleases() {
        assertEquals("4.1.44", MavenVersionUtils.resolveVersion("4.1.44",
                Arrays.asList("4.1.440.Final", "4.1.44.Beta1", "4.1.44-SNAPSHOT")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.1.44.Final", "4.1.44.Beta1", "4.1.44-SNAPSHOT", ""})
    void preservesExplicitQualifiersAndBlankVersions(String version) {
        assertEquals(version, MavenVersionUtils.resolveVersion(version,
                Collections.singletonList(version + ".Final")));
    }

    @Test
    void missingMetadataDoesNotInventVersion() {
        assertEquals("4.1.44", MavenVersionUtils.resolveVersion("4.1.44", Collections.emptyList()));
        assertEquals("4.1.44", MavenVersionUtils.resolveVersion("4.1.44", null));
        assertNull(MavenVersionUtils.resolveVersion(null, Collections.singletonList("4.1.44.Final")));
    }
}
