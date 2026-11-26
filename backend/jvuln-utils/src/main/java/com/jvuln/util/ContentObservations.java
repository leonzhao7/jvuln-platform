package com.jvuln.util;

import java.util.HashSet;
import java.util.Set;

/** Tracks distinct content actually returned by successful inspections. */
public final class ContentObservations {
    private final Set<String> fingerprints = new HashSet<>();

    public boolean record(String resource, String content) {
        if (ValueUtils.text(resource).trim().isEmpty() || ValueUtils.text(content).trim().isEmpty()) {
            return false;
        }
        return fingerprints.add(resource + "|" + ContentHash.sha256(content));
    }

    public int size() {
        return fingerprints.size();
    }
}
