package com.jvuln.util;

/** Shared source scope for AST indexing and patch seed selection. Test sources remain archived. */
public final class JavaSourceFiles {
    private JavaSourceFiles() {}
    public static boolean isProductionPath(String relative) {
        String path = "/" + ValueUtils.text(relative).replace('\\', '/');
        return !path.contains("/src/test/") && !path.contains("/src/it/")
                && !path.contains("/test/") && !path.contains("/tests/")
                && !path.contains("/target/") && !path.contains("/.git/");
    }
}
