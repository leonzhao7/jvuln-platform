package com.jvuln.llm;

/** Optional extensions around a logical LLM exchange, independent of transport retries. */
public interface LlmContextHook {

    /** Returns null when this call does not belong to the extension. */
    Exchange begin(LlmCall call, String model);

    interface Exchange {
        LlmCall getCall();
        void complete(LlmResponse response);
        void failed(Throwable error, String partialResponse);
    }
}
