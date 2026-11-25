package com.jvuln.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** Indexed, fsynced JSONL. Existing records stay authoritative; stale writers are refused. */
public final class JsonlFile {
    private final Path path;
    private final ObjectMapper mapper;
    private long expectedSize = -1;

    public JsonlFile(Path path, ObjectMapper mapper) {
        this.path = path;
        this.mapper = mapper.copy().disable(SerializationFeature.INDENT_OUTPUT);
    }

    public synchronized void scan(Visitor visitor) throws IOException {
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock ignored = file.tryLock()) {
            if (ignored == null) {
                throw new IOException("JSONL file is in use");
            }
            ByteBuffer buffer = ByteBuffer.allocate(65536);
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            long offset = 0;
            long consumed = 0;
            while (file.read(buffer) > 0) {
                ((java.nio.Buffer) buffer).flip();
                while (buffer.hasRemaining()) {
                    byte next = buffer.get();
                    consumed++;
                    if (next == '\n') {
                        byte[] bytes = line.toByteArray();
                        if (bytes.length == 0) {
                            throw new IOException("Empty JSONL record at " + offset);
                        }
                        visitor.accept(mapper.readTree(bytes), new Location(offset, bytes.length));
                        line.reset();
                        offset = consumed;
                    } else {
                        line.write(next);
                    }
                }
                ((java.nio.Buffer) buffer).clear();
            }
            if (line.size() > 0) {
                // Keep a torn final append for inspection before removing it from the live log.
                Path recovery = path.resolveSibling(path.getFileName() + ".partial-" + UUID.randomUUID());
                AtomicFiles.write(recovery, line.toByteArray());
                file.truncate(offset);
                file.force(true);
            }
            expectedSize = offset;
        }
    }

    public synchronized Location append(JsonNode record) throws IOException {
        if (expectedSize < 0) {
            throw new IllegalStateException("Scan JSONL before appending");
        }
        byte[] bytes = mapper.writeValueAsBytes(record);
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock ignored = file.tryLock()) {
            if (ignored == null || file.size() != expectedSize) {
                throw new IOException("JSONL changed since it was opened; refusing stale append");
            }
            Location location = new Location(expectedSize, bytes.length);
            file.position(expectedSize);
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) file.write(buffer);
            file.write(ByteBuffer.wrap(new byte[]{'\n'}));
            file.force(true);
            expectedSize += bytes.length + 1L;
            return location;
        }
    }

    public JsonNode read(Location location) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(location.length);
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ)) {
            long offset = location.offset;
            while (buffer.hasRemaining()) {
                int count = file.read(buffer, offset);
                if (count < 0) throw new IOException("JSONL record disappeared");
                offset += count;
            }
        }
        return mapper.readTree(new String(buffer.array(), StandardCharsets.UTF_8));
    }

    public interface Visitor {
        void accept(JsonNode record, Location location) throws IOException;
    }

    public static final class Location {
        private final long offset;
        private final int length;

        private Location(long offset, int length) {
            this.offset = offset;
            this.length = length;
        }
    }
}
