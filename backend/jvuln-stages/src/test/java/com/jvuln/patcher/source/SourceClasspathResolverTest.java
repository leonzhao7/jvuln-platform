package com.jvuln.patcher.source;

import com.jvuln.store.model.SourceSnapshotPair;
import com.jvuln.util.SourceArchivePair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SourceClasspathResolverTest {
    @TempDir Path root;

    @Test void leavesDependenciesAndParentPomsOutsideTheStageTwoScope() throws Exception {
        SourceSnapshotPair pair = pair();
        String pom = "<project><parent><groupId>external</groupId><artifactId>parent</artifactId><version>1</version></parent>"
                + "<dependencies><dependency><groupId>external</groupId><artifactId>library</artifactId><version>1</version>"
                + "</dependency></dependencies></project>";
        Files.write(pair.before.resolve("pom.xml"), pom.getBytes(StandardCharsets.UTF_8));
        List<String> gaps = new ArrayList<>();
        assertTrue(new SourceClasspathResolver().resolve(pair, pair.before, gaps).isEmpty());
        assertEquals(pom, new String(Files.readAllBytes(pair.before.resolve("pom.xml")), StandardCharsets.UTF_8));
        assertFalse(Files.exists(root.resolve("dependencies")));
        assertTrue(gaps.stream().anyMatch(gap -> gap.contains("external calls may remain unresolved")));
    }

    @Test void sourceSnapshotsWithoutBuildMetadataNeedNoAdditionalDownloads() throws Exception {
        SourceSnapshotPair pair = pair();
        SourceClasspathResolver resolver = new SourceClasspathResolver();
        assertTrue(resolver.resolve(pair, pair.before, new ArrayList<>()).isEmpty());
        assertTrue(resolver.resolve(pair, pair.after, new ArrayList<>()).isEmpty());
        assertFalse(Files.exists(pair.before.resolve("pom.xml")));
        assertFalse(Files.exists(pair.after.resolve("pom.xml")));
        assertFalse(Files.exists(root.resolve("dependencies")));
    }

    private SourceSnapshotPair pair() throws Exception {
        Path before = Files.createDirectories(root.resolve("before")), after = Files.createDirectories(root.resolve("after"));
        SourceArchivePair archives = new SourceArchivePair("maven-versions", "org.demo", "demo",
                new SourceArchivePair.Archive("1.0", "1.0", "", null, false), new SourceArchivePair.Archive("1.1", "1.1", "", null, false));
        return new SourceSnapshotPair(before, after, archives, 1, 1);
    }
}
