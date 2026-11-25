package com.jvuln.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TextSearch {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_./:$#-]{3,}");
    private static final Set<String> COMMON = new HashSet<>(Arrays.asList(
            "the", "and", "for", "this", "that", "with", "from", "into", "are", "was", "not",
            "task", "user", "source", "return", "json", "true", "false", "null", "stage", "analysis"));

    private TextSearch() {
    }

    public static List<String> terms(String text, int limit) {
        if (limit < 1) return new ArrayList<>();
        Set<String> result = new LinkedHashSet<>();
        Matcher matcher = WORD.matcher(ValueUtils.text(text).toLowerCase(Locale.ROOT));
        while (matcher.find() && result.size() < limit) {
            String word = matcher.group();
            if (!COMMON.contains(word) && !word.startsWith("cve-")) result.add(word);
        }
        return new ArrayList<>(result);
    }

    public static int score(String text, List<String> terms) {
        String lower = ValueUtils.text(text).toLowerCase(Locale.ROOT);
        int result = 0;
        for (String term : terms) if (lower.contains(term)) result++;
        return result;
    }

    /** A bounded excerpt around the first matching term, rather than only the start of a large record. */
    public static String excerpt(String text, List<String> terms, int budget) {
        String value = ValueUtils.text(text);
        String lower = value.toLowerCase(Locale.ROOT);
        int hit = -1;
        for (String term : terms) {
            int at = lower.indexOf(term);
            if (at >= 0 && (hit < 0 || at < hit)) hit = at;
        }
        if (hit < 0 || Utf8Text.bytes(value) <= budget) return Utf8Text.cap(value, budget);
        int from = Math.min(value.length(), Math.max(0, hit - budget / 8));
        if (from > 0 && Character.isLowSurrogate(value.charAt(from))) from--;
        String prefix = from > 0 ? "[earlier text omitted] " : "";
        String suffix = " [original retained on disk]";
        int spare = Math.max(0, budget - Utf8Text.bytes(prefix + suffix));
        return Utf8Text.head(prefix + Utf8Text.head(value.substring(from), spare) + suffix, budget);
    }
}
