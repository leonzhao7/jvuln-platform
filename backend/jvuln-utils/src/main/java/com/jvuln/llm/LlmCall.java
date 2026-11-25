package com.jvuln.llm;

public final class LlmCall {

    private final LlmRequest request;
    private final PromptContext promptContext;
    private final String contextPrompt;

    public LlmCall(LlmRequest request, PromptContext promptContext) {
        this(request, promptContext, null);
    }

    public LlmCall(LlmRequest request, PromptContext promptContext, String contextPrompt) {
        if (request == null) {
            throw new IllegalArgumentException("LLM request is required");
        }
        if (promptContext == null) {
            throw new IllegalArgumentException("Prompt context is required");
        }
        this.request = request;
        this.promptContext = promptContext;
        this.contextPrompt = contextPrompt;
    }

    public LlmRequest getRequest() {
        return request;
    }

    public PromptContext getPromptContext() {
        return promptContext;
    }

    /** Historical context is sent before the current task, without mutating business messages. */
    public String getContextPrompt() {
        return contextPrompt;
    }
}
