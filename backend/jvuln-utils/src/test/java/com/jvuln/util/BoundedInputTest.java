package com.jvuln.util;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundedInputTest {

    @Test
    void acceptsCompleteContentAtTheExactLimit() throws Exception {
        byte[] bytes = {1, 2, 3};

        assertArrayEquals(bytes, BoundedInput.read(new ByteArrayInputStream(bytes), 3, 3));
    }

    @Test
    void rejectsOversizedContentWithoutADeclaredLength() {
        IOException error = assertThrows(IOException.class,
                () -> BoundedInput.read(new ByteArrayInputStream(new byte[4]), 3, -1));

        assertTrue(error.getMessage().contains("size"));
    }

    @Test
    void rejectsContentThatEndsBeforeItsDeclaredLength() {
        IOException error = assertThrows(IOException.class,
                () -> BoundedInput.read(new ByteArrayInputStream(new byte[3]), 10, 8));

        assertTrue(error.getMessage().contains("declared content length"));
    }
}
