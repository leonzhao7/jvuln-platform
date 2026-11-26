package com.jvuln.util;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class SafePathResolver {

    private SafePathResolver() {
    }

    public static Path resolveExistingUnder(Path root, String relativePath) throws IOException {
        if (root == null || relativePath == null || relativePath.trim().isEmpty()) {
            throw new IllegalArgumentException("A root and relative path are required");
        }
        Path base = root.toAbsolutePath().normalize();
        Path relative;
        try {
            relative = Paths.get(relativePath);
        } catch (InvalidPathException e) {
            throw new SecurityException("Workspace path is invalid", e);
        }
        if (relative.isAbsolute()) {
            throw new SecurityException("Workspace path must be relative");
        }
        Path candidate = base.resolve(relative).normalize();
        if (!candidate.startsWith(base)) {
            throw new SecurityException("Workspace path escapes its root");
        }
        Path realRoot = base.toRealPath();
        Path realCandidate = candidate.toRealPath();
        if (!realCandidate.startsWith(realRoot)) {
            throw new SecurityException("Workspace path resolves outside its root");
        }
        return realCandidate;
    }
}
