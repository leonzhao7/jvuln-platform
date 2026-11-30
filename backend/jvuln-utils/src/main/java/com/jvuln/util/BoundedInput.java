package com.jvuln.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Reads complete content or fails; oversized and incomplete input is never returned as a preview. */
public final class BoundedInput {

    private BoundedInput() {
    }

    public static byte[] read(InputStream input, int maxBytes, long expectedLength) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("Byte limit must not be negative");
        if (expectedLength > maxBytes) throw new IOException("Input size exceeds limit");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > maxBytes) throw new IOException("Input size exceeds limit");
            output.write(buffer, 0, count);
        }
        if (expectedLength >= 0 && output.size() != expectedLength) {
            throw new IOException("Input ended before the declared content length");
        }
        return output.toByteArray();
    }
}
