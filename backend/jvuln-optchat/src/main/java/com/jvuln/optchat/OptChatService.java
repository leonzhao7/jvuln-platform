package com.jvuln.optchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.WorkspaceManager;

import javax.annotation.PreDestroy;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/** One lazily loaded memory per CVE, with a bounded idle cache and independent compactor workers. */
public final class OptChatService implements AutoCloseable {
    private final WorkspaceManager workspaceManager;
    private final ObjectMapper mapper;
    private final OptChatCompressor compressor;
    private final OptChatProperties options;
    private final ScheduledThreadPoolExecutor executor;
    private final Map<String, Slot> memories = new LinkedHashMap<>(16, 0.75f, true);
    private boolean closed;

    public OptChatService(WorkspaceManager workspaceManager, ObjectMapper mapper,
                          OptChatCompressor compressor, OptChatProperties options) {
        options.validate();
        this.workspaceManager = workspaceManager;
        this.mapper = mapper;
        this.compressor = compressor;
        this.options = options;
        AtomicInteger sequence = new AtomicInteger();
        executor = new ScheduledThreadPoolExecutor(options.getWorkers(), task -> {
            Thread thread = new Thread(task, "optchat-compactor-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
    }

    public synchronized Lease borrow(String cveId) throws IOException {
        if (closed) throw new IOException("OptChat service is closed");
        // Reuse the platform's CVE validation and workspace path handling.
        java.nio.file.Path directory = workspaceManager.getCvePath(cveId).resolve("optchat");
        Slot slot = memories.get(cveId);
        if (slot != null && !slot.memory.exists()) {
            if (slot.references > 0) throw new IOException("CVE memory was removed during a request");
            slot.memory.close();
            memories.remove(cveId);
            slot = null;
        }
        if (slot == null) {
            slot = new Slot(new OptChatMemory(directory, cveId, mapper, compressor, options, executor));
            memories.put(cveId, slot);
        }
        slot.references++;
        trim();
        return new Lease(this, slot);
    }

    private void trim() {
        Iterator<Slot> iterator = memories.values().iterator();
        while (memories.size() > options.getMaxLoadedCves() && iterator.hasNext()) {
            Slot slot = iterator.next();
            if (slot.references == 0) {
                slot.memory.close();
                iterator.remove();
            }
        }
    }

    private synchronized void release(Slot slot) {
        slot.references--;
        trim();
    }

    public synchronized void forget(String cveId) {
        Slot slot = memories.remove(cveId);
        if (slot != null) slot.memory.close();
    }

    @Override
    @PreDestroy
    public synchronized void close() {
        closed = true;
        for (Slot slot : memories.values()) slot.memory.close();
        memories.clear();
        executor.shutdownNow();
    }

    private static final class Slot {
        final OptChatMemory memory;
        int references;

        Slot(OptChatMemory memory) { this.memory = memory; }
    }

    public static final class Lease implements AutoCloseable {
        private final OptChatService service;
        private final Slot slot;
        private boolean closed;

        private Lease(OptChatService service, Slot slot) {
            this.service = service;
            this.slot = slot;
        }

        public OptChatMemory getMemory() { return slot.memory; }

        @Override
        public synchronized void close() {
            if (!closed) {
                closed = true;
                service.release(slot);
            }
        }
    }
}
