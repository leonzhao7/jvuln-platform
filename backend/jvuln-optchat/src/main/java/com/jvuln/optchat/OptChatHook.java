package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmContextHook;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmJsonCodec;
import com.jvuln.llm.LlmResponse;
import com.jvuln.util.ValueUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CancellationException;

public final class OptChatHook implements LlmContextHook {
    private final OptChatService service;
    private final LlmJsonCodec codec;

    public OptChatHook(OptChatService service, ObjectMapper mapper) {
        this.service = service;
        this.codec = new LlmJsonCodec(mapper);
    }

    @Override
    public Exchange begin(LlmCall call, String model) {
        String cveId = LlmConversationContext.getCveId();
        if (cveId == null || call.getRequest().getStage() == null) return null;
        JsonNode snapshot = codec.request(call);
        OptChatService.Lease lease = null;
        try {
            lease = service.borrow(cveId);
            String memory = lease.getMemory().prompt(cveId, snapshot);
            String existing = call.getContextPrompt();
            String prompt = memory == null ? existing : ValueUtils.text(existing) + (existing == null ? "" : "\n\n") + memory;
            LlmCall augmented = prompt == null ? call : new LlmCall(call.getRequest(), call.getPromptContext(), prompt);
            return new MemoryExchange(lease, snapshot, augmented, model);
        } catch (IOException error) {
            if (lease != null) lease.close();
            throw new UncheckedIOException(error);
        } catch (RuntimeException error) {
            if (lease != null) lease.close();
            throw error;
        }
    }

    private final class MemoryExchange implements Exchange {
        private final OptChatService.Lease lease;
        private final JsonNode request;
        private final LlmCall call;
        private final String model;

        MemoryExchange(OptChatService.Lease lease, JsonNode request, LlmCall call, String model) {
            this.lease = lease;
            this.request = request;
            this.call = call;
            this.model = model;
        }

        @Override
        public LlmCall getCall() { return call; }

        @Override
        public void complete(LlmResponse response) {
            try {
                save(codec.response(response), "complete", null);
            } finally {
                lease.close();
            }
        }

        @Override
        public void failed(Throwable error, String partialResponse) {
            try {
                String status = error instanceof CancellationException ? "cancelled" : "failed";
                JsonNode partial = partialResponse == null || partialResponse.isEmpty() ? null
                        : codec.response(new LlmResponse(partialResponse, 0, 0, model, status));
                save(partial, status, ValueUtils.errorMessage(error, 4096));
            } finally {
                lease.close();
            }
        }

        private void save(JsonNode response, String status, String error) {
            try {
                lease.getMemory().append(request, response, status, error);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
