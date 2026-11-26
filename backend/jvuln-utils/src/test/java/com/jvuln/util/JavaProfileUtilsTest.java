package com.jvuln.util;

import com.jvuln.store.entity.JavaProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JavaProfileUtilsTest {
    @ParameterizedTest
    @CsvSource({"8, 1.8", "1.8, 1.8", "11, 11", "17, 17", "21, 21"})
    void infersMavenVersionFromSelectedJavaVersion(String javaVersion, String expected) {
        JavaProfile profile = new JavaProfile();
        profile.setJavaVersion(javaVersion);
        assertEquals(expected, JavaProfileUtils.resolveMavenJavaVersion(profile));
        profile.setMavenJavaVersion(" \t ");
        assertEquals(expected, JavaProfileUtils.resolveMavenJavaVersion(profile));
    }

    @Test
    void usesExplicitMavenVersion() {
        JavaProfile profile = new JavaProfile();
        profile.setJavaVersion("17");
        profile.setMavenJavaVersion(" 11 ");
        assertEquals("11", JavaProfileUtils.resolveMavenJavaVersion(profile));
    }

    @Test
    void rejectsProfileWithoutEitherVersion() {
        assertThrows(IllegalArgumentException.class,
                () -> JavaProfileUtils.resolveMavenJavaVersion(new JavaProfile()));
    }
}
