package com.jvuln.util;

import java.nio.charset.StandardCharsets;

/** Byte budgets for model prompts, preserving Unicode code points. */
public final class Utf8Text {
    private Utf8Text() {
    }

    public static int bytes(String value) {
        return ValueUtils.text(value).getBytes(StandardCharsets.UTF_8).length;
    }

    public static String head(String value, int budget) {
        requireBudget(budget);
        String text = ValueUtils.text(value);
        int end = 0;
        int size = 0;
        while (end < text.length()) {
            int point = text.codePointAt(end);
            int next = pointBytes(point);
            if (size + next > budget) {
                break;
            }
            size += next;
            end += Character.charCount(point);
        }
        return text.substring(0, end);
    }

    public static String tail(String value, int budget) {
        requireBudget(budget);
        String text = ValueUtils.text(value);
        int start = text.length();
        int size = 0;
        while (start > 0) {
            int point = text.codePointBefore(start);
            int next = pointBytes(point);
            if (size + next > budget) {
                break;
            }
            size += next;
            start -= Character.charCount(point);
        }
        return text.substring(start);
    }

    /** Only the rendered copy is bounded; callers keep the original in their store. */
    public static String cap(String value, int budget) {
        requireBudget(budget);
        String text = ValueUtils.text(value);
        if (bytes(text) <= budget) {
            return text;
        }
        String marker = "\n[... omitted; original retained on disk ...]\n";
        int spare = budget - bytes(marker);
        if (spare < 2) {
            return head(text, budget);
        }
        return head(text, spare / 2) + marker + tail(text, spare - spare / 2);
    }

    public static String flat(String value) {
        return ValueUtils.text(value).replaceAll("[\\r\\n]+", " ");
    }

    private static int pointBytes(int point) {
        if (point <= 0x7f) return 1;
        if (point <= 0x7ff) return 2;
        if (point >= 0xd800 && point <= 0xdfff) return 1;
        return point <= 0xffff ? 3 : 4;
    }

    private static void requireBudget(int budget) {
        if (budget < 0) {
            throw new IllegalArgumentException("Byte budget must not be negative");
        }
    }
}
