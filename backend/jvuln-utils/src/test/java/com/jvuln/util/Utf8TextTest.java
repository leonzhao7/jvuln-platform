package com.jvuln.util;

import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class Utf8TextTest {
    @Test
    void byteBudgetsPreserveUnicodeAndBothEndsOfLongContext() {
        String text = "BEGIN-漏洞🧪-" + String.join("", Collections.nCopies(1000, "上下文🧠")) + "-漏洞🧪-END";
        for (int budget : new int[]{0, 1, 4, 16, 128, 1024}) {
            String result = Utf8Text.cap(text, budget);
            assertTrue(Utf8Text.bytes(result) <= budget);
            assertFalse(result.contains("\ufffd"));
            if (!result.isEmpty()) {
                assertFalse(Character.isHighSurrogate(result.charAt(result.length() - 1)));
                assertFalse(Character.isLowSurrogate(result.charAt(0)));
            }
        }
        String capped = Utf8Text.cap(text, 128);
        assertTrue(capped.startsWith("BEGIN-"));
        assertTrue(capped.endsWith("-END"));
        assertTrue(capped.contains("original retained on disk"));
    }
}
