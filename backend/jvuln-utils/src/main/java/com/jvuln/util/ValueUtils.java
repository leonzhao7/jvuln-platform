package com.jvuln.util;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ValueUtils {

    private ValueUtils() {
    }

    public static String text(String value) {
        return value == null ? "" : value;
    }

    public static String limit(String value, int maxLength) {
        requireNonNegative(maxLength);
        String normalized = text(value);
        return normalized.length() <= maxLength
                ? normalized : normalized.substring(0, maxLength);
    }

    public static String errorMessage(Throwable error, int maxLength) {
        requireNonNegative(maxLength);
        if (error == null) {
            return "";
        }
        String message = error.getMessage() == null
                ? error.getClass().getSimpleName() : error.getMessage();
        return limit(message, maxLength);
    }

    public static void rethrowIfInterrupted(Throwable error, String message) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 32; depth++) {
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                break;
            }
            cause = cause.getCause();
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException(message, error);
        }
    }

    public static <T> List<T> immutableList(List<T> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<T>(values));
    }

    public static Map<String, Object> jsonFields(JsonNode node) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (node == null || !node.isObject()) return values;
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            values.put(field.getKey(), field.getValue());
        }
        return values;
    }

    private static void requireNonNegative(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Length limit must not be negative");
        }
    }
}
