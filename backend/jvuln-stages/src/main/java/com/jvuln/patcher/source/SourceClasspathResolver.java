package com.jvuln.patcher.source;

import com.jvuln.store.model.SourceSnapshotPair;
import org.springframework.stereotype.Component;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/** Stage 2 resolves the affected component's sources and JDK types without downloading dependencies. */
@Component
public class SourceClasspathResolver {
    public List<Path> resolve(SourceSnapshotPair pair, Path source, List<String> gaps) throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Source analysis cancelled");
        gaps.add("Dependency classpath omitted: Stage 2 is scoped to the affected component and JDK; external calls may remain unresolved.");
        return Collections.emptyList();
    }
}
