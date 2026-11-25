package com.jvuln.store;

/** Optional workspace extensions can stop their background writers before a CVE is deleted. */
@FunctionalInterface
public interface WorkspaceLifecycleHook {
    void beforeDelete(String cveId);
}
