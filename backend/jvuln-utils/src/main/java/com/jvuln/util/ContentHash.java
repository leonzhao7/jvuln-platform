package com.jvuln.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class ContentHash {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ContentHash() {
    }

    public static String sha256(String text) {
        return sha256(ValueUtils.text(text).getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            char[] result = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                result[i * 2] = HEX[(digest[i] & 0xff) >>> 4];
                result[i * 2 + 1] = HEX[digest[i] & 0xf];
            }
            return new String(result);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", error);
        }
    }
}
