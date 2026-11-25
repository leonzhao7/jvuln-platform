package com.jvuln.optchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.LlmProtocolCaller;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptContext;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.util.Utf8Text;
import com.jvuln.util.ValueUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Uses the existing protocol factory directly, so summary requests cannot recursively log themselves. */
public final class LlmOptChatCompressor implements OptChatCompressor {
    private final LlmConfigProvider configs;
    private final LlmCallerFactory callers;
    private final ObjectMapper mapper;
    private final OptChatProperties options;
    private final LlmConfigProvider.ActiveConfig fallback;
    private final String systemPrompt;

    public LlmOptChatCompressor(LlmConfigProvider configs, LlmCallerFactory callers, ObjectMapper mapper,
                                OptChatProperties options, LlmConfigProvider.ActiveConfig fallback, String prompt) {
        this.configs = configs;
        this.callers = callers;
        this.mapper = mapper;
        this.options = options;
        this.fallback = fallback;
        this.systemPrompt = prompt.replace("@@NODE_BYTES@@", Integer.toString(options.getNodeBytes()));
    }

    @Override
    public String compress(Input input) throws Exception {
        LlmConfigProvider.ActiveConfig active = configs.getActive();
        if (active == null) active = fallback;
        String model = ValueUtils.text(options.getCompactorModel()).trim();
        if (!model.isEmpty()) active = new LlmConfigProvider.ActiveConfig(active.getBaseUrl(), active.getApiKey(),
                model, active.getEndpoint(), active.getUserAgent());
        LlmProtocolCaller caller = callers.createCaller(active, mapper);
        List<LlmRequest.ContentBlock> images = input.getImages();
        String best = null;
        String guidance = "";
        for (int attempt = 0; attempt < 3; attempt++) {
            LlmResponse reply;
            try {
                reply = caller.chat(call(input, images, guidance));
            } catch (RuntimeException failure) {
                if (images.isEmpty()) throw failure;
                images = Collections.emptyList();
                reply = caller.chat(call(input, images, "Images are unavailable; keep their references and do not infer their contents."));
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("OptChat compaction cancelled");
            String reason = ValueUtils.text(reply.getFinishReason());
            if ("failed".equals(reason) || "error".equals(reason)) throw new IllegalStateException("Compactor provider failed");
            if ("refusal".equals(reason) || "content_filter".equals(reason)) throw new Refused("Compactor declined the summary");
            if (reply.hasToolUse() || "length".equals(reason) || "max_tokens".equals(reason)
                    || "max_output_tokens".equals(reason) || "incomplete".equals(reason)) continue;
            String line = Utf8Text.flat(ValueUtils.text(reply.getContent()).trim()).replaceFirst("^\\d+\\+\\d+\\|\\s*", "");
            if (line.isEmpty()) continue;
            if (best == null || Utf8Text.bytes(line) < Utf8Text.bytes(best)) best = line;
            if (Utf8Text.bytes(line) <= options.getNodeBytes()
                    && (!images.isEmpty() || Utf8Text.bytes(line) < Utf8Text.bytes(input.getSource()))) return line;
            guidance = "Your previous draft was " + Utf8Text.bytes(line) + " UTF-8 bytes. Rewrite it within "
                    + options.getNodeBytes() + " bytes, keeping concrete facts and uncertainty. Draft: "
                    + Utf8Text.cap(line, options.getNodeBytes() * 2);
        }
        if (best == null) throw new Refused("Compactor returned no complete text summary");
        return Utf8Text.cap(best, options.getNodeBytes());
    }

    private LlmCall call(Input input, List<LlmRequest.ContentBlock> images, String guidance) {
        List<LlmRequest.ContentBlock> content = new ArrayList<>();
        content.add(LlmRequest.ContentBlock.text(input.getContext() + "\n\nHistorical range " + input.getPart().label()
                + ":\n<source>\n" + input.getSource() + "\n</source>\n" + guidance));
        content.addAll(images);
        LlmRequest request = LlmRequest.generation(LlmPromptStage.REASONING,
                "Produce one factual archive summary line.", Collections.singletonList(new LlmRequest.Message("user", content)));
        return new LlmCall(request, new PromptContext(systemPrompt, null));
    }
}
