package com.jvuln.store.model;

import com.jvuln.util.SourceArchivePair;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SourceSnapshotPair {
    public final Path before;
    public final Path after;
    @com.fasterxml.jackson.annotation.JsonIgnore
    public final SourceArchivePair archives;
    public final int beforeFileCount;
    public final int afterFileCount;

    public SourceSnapshotPair(Path before, Path after, SourceArchivePair archives, int beforeCount, int afterCount) {
        this.before = before;
        this.after = after;
        this.archives = archives;
        this.beforeFileCount = beforeCount;
        this.afterFileCount = afterCount;
    }

    public Map<String, Object> metadata(Path workspace) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", "retained");
        out.put("origin", archives.origin);
        out.put("groupId", archives.groupId);
        out.put("artifactId", archives.artifactId);
        out.put("before", side(workspace, before, archives.before, beforeFileCount));
        out.put("after", side(workspace, after, archives.after, afterFileCount));
        return out;
    }

    private Map<String, Object> side(Path workspace, Path path, SourceArchivePair.Archive archive, int count) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", workspace.relativize(path).toString().replace('\\', '/'));
        out.put("revision", archive.revision);
        out.put("version", archive.version);
        out.put("url", archive.url);
        out.put("javaFileCount", count);
        if (archive.bytes != null) out.put("archiveSha256", com.jvuln.util.ContentHash.sha256(archive.bytes));
        return out;
    }
}
