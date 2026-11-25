package com.jvuln.llm;

/**
 * Per-CVE thread-local context for LLM requests.
 */
public final class LlmConversationContext {

    private static final ThreadLocal<String> RELEVANT_DIFF = new ThreadLocal<>();
    private static final ThreadLocal<String> CVE_ID = new ThreadLocal<>();

    private LlmConversationContext() {
    }

    public static void setRelevantDiff(String diff) {
        if (diff != null && !diff.trim().isEmpty()) {
            RELEVANT_DIFF.set(diff);
        }
    }

    public static String getRelevantDiff() {
        return RELEVANT_DIFF.get();
    }

    public static String getCveId() {
        return CVE_ID.get();
    }

    public static Scope bindCve(String cveId) {
        Snapshot previous = capture();
        if (!java.util.Objects.equals(cveId, previous.cveId)) RELEVANT_DIFF.remove();
        set(CVE_ID, cveId);
        return new Scope(previous);
    }

    /** Capture at call creation; reactive subscriptions may run after the pipeline scope has closed. */
    public static Snapshot capture() {
        return new Snapshot(CVE_ID.get(), RELEVANT_DIFF.get());
    }

    public static void clear() {
        RELEVANT_DIFF.remove();
        CVE_ID.remove();
    }

    private static void set(ThreadLocal<String> local, String value) {
        if (value == null) {
            local.remove();
        } else {
            local.set(value);
        }
    }

    public static final class Snapshot {
        private final String cveId;
        private final String relevantDiff;

        private Snapshot(String cveId, String relevantDiff) {
            this.cveId = cveId;
            this.relevantDiff = relevantDiff;
        }

        public Scope bind() {
            Snapshot previous = capture();
            set(CVE_ID, cveId);
            set(RELEVANT_DIFF, relevantDiff);
            return new Scope(previous);
        }
    }

    public static final class Scope implements AutoCloseable {
        private final Snapshot previous;
        private boolean closed;

        private Scope(Snapshot previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                set(CVE_ID, previous.cveId);
                set(RELEVANT_DIFF, previous.relevantDiff);
            }
        }
    }
}
