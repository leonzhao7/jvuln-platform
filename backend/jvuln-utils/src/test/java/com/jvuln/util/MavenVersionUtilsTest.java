package com.jvuln.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MavenVersionUtilsTest {
    @Test void picksThePublishedMaintenancePredecessorForGroovy248() {
        assertEquals("2.4.7", MavenVersionUtils.previousReleaseInBranch("2.4.8",
                Arrays.asList("2.4.3", "2.5.0", "2.4.8", "2.4.7", "2.4.8-RC1", "2.3.9")));
    }

    @Test void neverUsesAnotherMaintenanceBranchOrInventsAPredecessor() {
        assertNull(MavenVersionUtils.previousReleaseInBranch("2.4.8", Arrays.asList("2.3.9", "2.5.0")));
        assertNull(MavenVersionUtils.previousReleaseInBranch("2.4.8", Collections.emptyList()));
        assertEquals("4.1.43.Final", MavenVersionUtils.previousReleaseInBranch("4.1.44.Final",
                Arrays.asList("4.1.43.Final", "4.1.44.CR1", "4.0.99.Final")));
    }

    @Test void ordersPublishedReleasesAndHonorsTheActualAffectedBound() {
        java.util.List<String> published = Arrays.asList("1.11", "1.9", "1.10", "2.0", "1.12-RC1");
        assertEquals("1.11", MavenVersionUtils.previousRelease("2.0", published, "<= 1.11"));
        assertEquals("1.10", MavenVersionUtils.previousRelease("2.0", published, "< 1.11"));
        assertEquals("1.11", MavenVersionUtils.previousRelease("2.0", published, "1.11"));
        assertNull(MavenVersionUtils.previousRelease("1.9", published, "1.9"));
    }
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
