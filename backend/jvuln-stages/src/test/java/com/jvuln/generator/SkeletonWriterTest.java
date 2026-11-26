package com.jvuln.generator;

import com.jvuln.generator.workspace.WorkspaceSkeletonGenerator;
import com.jvuln.store.entity.JavaProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkeletonWriterTest {
    @TempDir
    Path workspace;

    @Test
    void bothSkeletonGeneratorsDeriveMavenJavaVersionWhenUnset() throws Exception {
        JavaProfile profile = profile("8", "");
        Path agentDemo = workspace.resolve("agent/vuln-demo");
        Path workspaceDemo = workspace.resolve("workspace/vuln-demo");

        new SkeletonWriter().writeMinimalSkeleton(agentDemo, profile);
        new WorkspaceSkeletonGenerator().writeMinimalSkeleton(workspaceDemo, profile);

        assertTrue(readPom(agentDemo).contains("<java.version>1.8</java.version>"));
        assertTrue(readPom(workspaceDemo).contains("<java.version>1.8</java.version>"));
    }

    @Test
    void resumedSkeletonRepairsEmptyJavaVersionAndKeepsExistingDependencies() throws Exception {
        Path demo = workspace.resolve("vuln-demo");
        Files.createDirectories(demo);
        String pom = "<project><properties><java.version> \n </java.version></properties>"
                + "<dependencies><dependency><artifactId>xstream</artifactId><version>1.4.15</version>"
                + "</dependency></dependencies></project>";
        Files.write(demo.resolve("pom.xml"), pom.getBytes(StandardCharsets.UTF_8));

        new SkeletonWriter().writeMinimalSkeleton(demo, profile("8", ""));

        assertEquals(pom.replace("<java.version> \n </java.version>", "<java.version>1.8</java.version>"),
                readPom(demo));
    }

    @Test
    void resumedSkeletonKeepsConfiguredJavaVersion() throws Exception {
        Path demo = workspace.resolve("vuln-demo");
        Files.createDirectories(demo);
        String pom = "<project><properties><java.version>11</java.version></properties></project>";
        Files.write(demo.resolve("pom.xml"), pom.getBytes(StandardCharsets.UTF_8));

        new SkeletonWriter().writeMinimalSkeleton(demo, profile("8", ""));

        assertEquals(pom, readPom(demo));
    }

    private JavaProfile profile(String javaVersion, String mavenVersion) {
        JavaProfile profile = new JavaProfile();
        profile.setJavaVersion(javaVersion);
        profile.setMavenJavaVersion(mavenVersion);
        profile.setSpringBootVersion("2.7.18");
        profile.setJavaHome(System.getProperty("java.home"));
        return profile;
    }

    private String readPom(Path demo) throws Exception {
        return new String(Files.readAllBytes(demo.resolve("pom.xml")), StandardCharsets.UTF_8);
    }
}
