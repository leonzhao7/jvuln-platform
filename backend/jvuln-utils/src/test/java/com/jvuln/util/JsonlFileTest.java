package com.jvuln.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class JsonlFileTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    @Test
    void indexesExactUnicodeRecordsEvenWhenTheHostMapperUsesPrettyPrinting() throws Exception {
        Path path = Files.createFile(directory.resolve("log.jsonl"));
        JsonlFile file = new JsonlFile(path, mapper);
        file.scan((record, location) -> fail("empty log"));
        String text = String.join("", java.util.Collections.nCopies(25000, "漏洞🧪\n"));
        JsonNode record = mapper.createObjectNode().put("text", text).put("id", 1);
        JsonlFile.Location location = file.append(record);
        assertEquals(text, file.read(location).path("text").asText());
        List<JsonNode> loaded = new ArrayList<>();
        new JsonlFile(path, mapper).scan((value, offset) -> loaded.add(value));
        assertEquals(1, loaded.size());
        assertEquals(record, loaded.get(0));
        try (Stream<String> lines = Files.lines(path)) { assertEquals(1, lines.count()); }
    }

    @Test
    void refusesStaleWritersWithoutChangingCommittedBytes() throws Exception {
        Path path = Files.createFile(directory.resolve("log.jsonl"));
        JsonlFile first = new JsonlFile(path, mapper);
        JsonlFile second = new JsonlFile(path, mapper);
        first.scan((record, location) -> { });
        second.scan((record, location) -> { });
        first.append(mapper.createObjectNode().put("id", 1));
        byte[] committed = Files.readAllBytes(path);
        assertThrows(IOException.class, () -> second.append(mapper.createObjectNode().put("id", 2)));
        assertArrayEquals(committed, Files.readAllBytes(path));
    }

    @Test
    void quarantinesOnlyATornTailAndResumesAfterTheLastCommittedRecord() throws Exception {
        Path path = Files.createFile(directory.resolve("log.jsonl"));
        JsonlFile file = new JsonlFile(path, mapper);
        file.scan((record, location) -> { });
        file.append(mapper.createObjectNode().put("id", 1));
        byte[] torn = "{\"id\":2,\"text\":\"未完成".getBytes(StandardCharsets.UTF_8);
        Files.write(path, torn, StandardOpenOption.APPEND);
        List<JsonNode> recovered = new ArrayList<>();
        JsonlFile reopened = new JsonlFile(path, mapper);
        reopened.scan((value, location) -> recovered.add(value));
        assertEquals(1, recovered.size());
        Path saved;
        try (Stream<Path> files = Files.list(directory)) {
            saved = files.filter(value -> value.getFileName().toString().startsWith("log.jsonl.partial-")).findFirst().get();
        }
        assertArrayEquals(torn, Files.readAllBytes(saved));
        reopened.append(mapper.createObjectNode().put("id", 2));
        recovered.clear();
        reopened.scan((value, location) -> recovered.add(value));
        assertEquals(2, recovered.size());
    }

    @Test
    void neverRewritesAnInvalidCompleteRecordOrRecreatesADeletedStore() throws Exception {
        Path path = Files.createFile(directory.resolve("log.jsonl"));
        byte[] corrupt = "{\"id\":1}\ncorrupt\n".getBytes(StandardCharsets.UTF_8);
        Files.write(path, corrupt);
        JsonlFile file = new JsonlFile(path, mapper);
        assertThrows(IOException.class, () -> file.scan((record, location) -> { }));
        assertArrayEquals(corrupt, Files.readAllBytes(path));
        Files.write(path, new byte[0]);
        file.scan((record, location) -> { });
        Files.delete(path);
        assertThrows(IOException.class, () -> file.append(mapper.createObjectNode().put("id", 2)));
        assertFalse(Files.exists(path));
    }
}
