package com.jvuln.collector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MineruUrlExtractorTest {

    @Test
    void extractsFullMarkdownFromMineruResultArchive() throws Exception {
        MineruUrlExtractor extractor = new MineruUrlExtractor("", new ObjectMapper());

        String markdown = extractor.extractFullMarkdown(zip(
                "task/result/full.md", "# PoC\nSend payload"));

        assertEquals("# PoC\nSend payload", markdown);
    }

    @Test
    void rejectsMineruArchiveWithoutFullMarkdown() throws Exception {
        MineruUrlExtractor extractor = new MineruUrlExtractor("", new ObjectMapper());

        assertThrows(java.io.IOException.class,
                () -> extractor.extractFullMarkdown(zip("task/result/layout.json", "{}")));
    }

    private byte[] zip(String path, String content) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(path));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }
}
