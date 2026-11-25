package com.jvuln.optchat;

import com.jvuln.llm.LlmRequest;
import com.jvuln.util.ValueUtils;

import java.util.List;

@FunctionalInterface
public interface OptChatCompressor {
    String compress(Input input) throws Exception;

    /** A model answered but could not produce a summary, as distinct from a transient request failure. */
    final class Refused extends Exception {
        public Refused(String message) { super(message); }
    }

    final class Input {
        private final MemoryPart part;
        private final String context;
        private final String source;
        private final List<LlmRequest.ContentBlock> images;

        public Input(MemoryPart part, String context, String source, List<LlmRequest.ContentBlock> images) {
            this.part = part;
            this.context = context;
            this.source = source;
            this.images = ValueUtils.immutableList(images);
        }

        public MemoryPart getPart() { return part; }
        public String getContext() { return context; }
        public String getSource() { return source; }
        public List<LlmRequest.ContentBlock> getImages() { return images; }
    }
}
