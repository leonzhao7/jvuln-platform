package com.jvuln.util;

/** Complete downloaded archives, passed from patch location to persistent source analysis. */
public final class SourceArchivePair {
    public final String origin;
    public final String groupId;
    public final String artifactId;
    public final Archive before;
    public final Archive after;

    public SourceArchivePair(String origin, String groupId, String artifactId, Archive before, Archive after) {
        this.origin = origin;
        this.groupId = groupId;
        this.artifactId = artifactId;
        this.before = before;
        this.after = after;
    }

    public static final class Archive {
        public final String revision;
        public final String version;
        public final String url;
        public final byte[] bytes;
        public final boolean stripRoot;

        public Archive(String revision, String version, String url, byte[] bytes, boolean stripRoot) {
            this.revision = revision;
            this.version = version;
            this.url = url;
            this.bytes = bytes;
            this.stripRoot = stripRoot;
        }
    }
}
