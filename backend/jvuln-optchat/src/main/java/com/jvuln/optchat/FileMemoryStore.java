package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.LlmRequest;
import com.jvuln.util.AtomicFiles;
import com.jvuln.util.BoundedCache;
import com.jvuln.util.JsonlFile;
import com.jvuln.util.Utf8Text;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Only indexes are retained in RAM; exact exchanges and summary texts are read on demand. */
final class FileMemoryStore {
    private static final List<String> KINDS = Arrays.asList("user", "talk", "tool", "echo", "note");
    private final Path directory;
    private final String cveId;
    private final ObjectMapper mapper;
    private final JsonlFile log;
    private final JsonlFile tree;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<MemoryPart, Node> nodes = new HashMap<>();
    private final BoundedCache<JsonlFile.Location, JsonNode> exchangeCache = new BoundedCache<>(2);
    private final BoundedCache<MemoryPart, String> summaryCache = new BoundedCache<>(256);
    private JsonlFile.Location lastExchange;
    private long exchanges;

    FileMemoryStore(Path directory, String cveId, ObjectMapper mapper) throws IOException {
        this.directory = directory;
        this.cveId = cveId;
        this.mapper = mapper;
        Files.createDirectories(directory);
        createFile(directory.resolve("log.jsonl"));
        createFile(directory.resolve("tree.jsonl"));
        log = new JsonlFile(directory.resolve("log.jsonl"), mapper);
        tree = new JsonlFile(directory.resolve("tree.jsonl"), mapper);
        log.scan(this::indexExchange);
        tree.scan(this::indexNode);
    }

    private void createFile(Path path) throws IOException {
        try (java.io.OutputStream ignored = Files.newOutputStream(path,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            // Append mode also leaves existing authoritative bytes untouched.
        }
    }

    private void indexExchange(JsonNode record, JsonlFile.Location location) throws IOException {
        if (record.path("version").asInt() != 1 || !cveId.equals(record.path("cveId").asText())
                || !record.path("request").isObject() || !record.path("entries").isArray()
                || !record.path("exchange").isIntegralNumber()
                || record.path("exchange").asLong() != exchanges) {
            throw new IOException("Invalid OptChat exchange record");
        }
        String date = record.path("date").asText();
        try {
            Instant.parse(date);
        } catch (RuntimeException error) {
            throw new IOException("Invalid OptChat exchange date", error);
        }
        List<Entry> added = new ArrayList<>();
        int local = 0;
        for (JsonNode entry : record.path("entries")) {
            int id = entries.size() + added.size();
            String kind = entry.path("kind").asText();
            if (!entry.path("i").isIntegralNumber() || entry.path("i").asLong() != id
                    || !KINDS.contains(kind) || !entry.path("text").isTextual()) {
                throw new IOException("Invalid/noncontiguous OptChat log");
            }
            added.add(new Entry(id, kind, date, location, local++, entry.has("imagePointer")));
        }
        entries.addAll(added);
        lastExchange = location;
        exchanges++;
    }

    private void indexNode(JsonNode record, JsonlFile.Location location) throws IOException {
        try {
            if (!record.path("l").isIntegralNumber() || !record.path("i").isIntegralNumber()
                    || !record.path("text").isTextual()) {
                throw new IllegalArgumentException("Missing node fields");
            }
            MemoryPart part = new MemoryPart(record.path("l").asInt(), record.path("i").asInt());
            int size = Utf8Text.bytes(Utf8Text.flat(record.path("text").asText()));
            if (part.end() > entries.size() || size == 0 || record.path("size").asInt(-1) != size) {
                throw new IllegalArgumentException("Invalid node range or size");
            }
            nodes.put(part, new Node(part, size, location));
        } catch (RuntimeException error) {
            throw new IOException("Invalid OptChat summary record", error);
        }
    }

    JsonNode lastExchange() throws IOException {
        return lastExchange == null ? null : exchange(lastExchange);
    }

    long exchangeCount() { return exchanges; }
    List<Entry> entries() { return entries; }
    Map<MemoryPart, Node> nodes() { return nodes; }
    Path directory() { return directory; }
    String cveId() { return cveId; }

    boolean exists() {
        return Files.isRegularFile(directory.resolve("log.jsonl"))
                && Files.isRegularFile(directory.resolve("tree.jsonl"));
    }

    String text(int id) throws IOException {
        Entry entry = entries.get(id);
        return exchange(entry.location).path("entries").path(entry.local).path("text").asText();
    }

    LlmRequest.ContentBlock image(int id) throws IOException {
        Entry entry = entries.get(id);
        if (!entry.image) return null;
        JsonNode record = exchange(entry.location);
        String pointer = record.path("entries").path(entry.local).path("imagePointer").asText();
        JsonNode block = record.at(pointer);
        if (!"image".equals(block.path("type").asText()) || !block.path("base64Data").isTextual()) {
            throw new IOException("OptChat image reference is missing");
        }
        return LlmRequest.ContentBlock.image(block.path("mediaType").asText(), block.path("base64Data").asText());
    }

    String summary(MemoryPart part) throws IOException {
        String cached = summaryCache.get(part);
        if (cached != null) return cached;
        Node node = nodes.get(part);
        if (node == null) return null;
        String text = tree.read(node.location).path("text").asText();
        summaryCache.put(part, text);
        return text;
    }

    private JsonNode exchange(JsonlFile.Location location) throws IOException {
        JsonNode cached = exchangeCache.get(location);
        if (cached != null) return cached;
        JsonNode record = log.read(location);
        exchangeCache.put(location, record);
        return record;
    }

    void append(JsonNode request, JsonNode response, ArrayNode added, String status, String error) throws IOException {
        ObjectNode record = mapper.createObjectNode();
        record.put("version", 1);
        record.put("cveId", cveId);
        record.put("exchange", exchanges);
        record.put("receipt", UUID.randomUUID().toString());
        record.put("date", Instant.now().toString());
        record.put("status", status);
        record.put("error", error);
        record.set("request", request);
        record.set("response", response);
        for (int i = 0; i < added.size(); i++) ((ObjectNode) added.get(i)).put("i", entries.size() + i);
        record.set("entries", added);
        JsonlFile.Location location = log.append(record);
        indexExchange(record, location);
        exchangeCache.put(location, record);
    }

    void appendNode(MemoryPart part, String text) throws IOException {
        ObjectNode record = mapper.createObjectNode();
        record.put("l", part.getLevel());
        record.put("i", part.getIndex());
        record.put("text", text);
        record.put("size", Utf8Text.bytes(Utf8Text.flat(text)));
        JsonlFile.Location location = tree.append(record);
        indexNode(record, location);
        summaryCache.put(part, text);
    }

    JsonNode loadView() throws IOException {
        Path path = directory.resolve("view.json");
        if (!Files.exists(path)) return null;
        try {
            return mapper.readTree(path.toFile());
        } catch (IOException ignored) {
            // This is a derived checkpoint. The immutable log and tree can rebuild it.
            return null;
        }
    }

    void saveView(List<MemoryPart> parts, boolean merging) throws IOException {
        ObjectNode view = mapper.createObjectNode();
        view.put("merging", merging);
        ArrayNode saved = view.putArray("parts");
        for (MemoryPart part : parts) saved.addArray().add(part.getLevel()).add(part.getIndex());
        AtomicFiles.write(directory.resolve("view.json"), mapper.writeValueAsBytes(view));
    }

    JsonNode exchangeForMessage(int id) throws IOException {
        return exchange(entries.get(id).location).deepCopy();
    }

    static final class Entry {
        final int id;
        final String kind;
        final String date;
        final JsonlFile.Location location;
        final int local;
        final boolean image;

        Entry(int id, String kind, String date, JsonlFile.Location location, int local, boolean image) {
            this.id = id;
            this.kind = kind;
            this.date = date;
            this.location = location;
            this.local = local;
            this.image = image;
        }
    }

    static final class Node {
        final MemoryPart part;
        final int size;
        final JsonlFile.Location location;

        Node(MemoryPart part, int size, JsonlFile.Location location) {
            this.part = part;
            this.size = size;
            this.location = location;
        }
    }
}
