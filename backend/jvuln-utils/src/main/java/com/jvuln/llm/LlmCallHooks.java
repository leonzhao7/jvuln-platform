package com.jvuln.llm;

import com.jvuln.util.ValueUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Keeps optional context extensions from changing the result or error of a provider call. */
public final class LlmCallHooks {
    private static final Logger log = LoggerFactory.getLogger(LlmCallHooks.class);
    private final List<LlmContextHook> hooks;

    public LlmCallHooks(List<LlmContextHook> hooks) {
        this.hooks = ValueUtils.immutableList(hooks);
    }

    public boolean hasHooks() { return !hooks.isEmpty(); }

    public Invocation begin(LlmCall call, String model) {
        List<LlmContextHook.Exchange> exchanges = new ArrayList<>();
        LlmCall current = call;
        for (LlmContextHook hook : hooks) {
            try {
                LlmContextHook.Exchange exchange = hook.begin(current, model);
                if (exchange != null) {
                    LlmCall augmented = exchange.getCall();
                    if (augmented == null) {
                        throw new IllegalStateException("Context hook returned no call");
                    }
                    exchanges.add(exchange);
                    current = augmented;
                }
            } catch (RuntimeException error) {
                warn(error);
            }
        }
        return new Invocation(current, exchanges);
    }

    private static void warn(RuntimeException error) {
        log.warn("Optional LLM context update failed: {}", error.getClass().getSimpleName());
        log.debug("LLM context extension failure", error);
    }

    public static final class Invocation {
        private final LlmCall call;
        private final List<LlmContextHook.Exchange> exchanges;
        private final AtomicBoolean finished = new AtomicBoolean();

        private Invocation(LlmCall call, List<LlmContextHook.Exchange> exchanges) {
            this.call = call;
            this.exchanges = exchanges;
        }

        public LlmCall getCall() {
            return call;
        }

        public void complete(LlmResponse response) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            for (LlmContextHook.Exchange exchange : exchanges) {
                try {
                    exchange.complete(response);
                } catch (RuntimeException error) {
                    warn(error);
                }
            }
        }

        public void failed(Throwable error, String partialResponse) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            for (LlmContextHook.Exchange exchange : exchanges) {
                try {
                    exchange.failed(error, partialResponse);
                } catch (RuntimeException failure) {
                    warn(failure);
                }
            }
        }

        public Flux<String> stream(Supplier<Flux<String>> source, String model) {
            if (exchanges.isEmpty()) {
                return source.get();
            }
            StringBuffer text = new StringBuffer();
            try {
                return source.get()
                        .doOnNext(text::append)
                        .doOnComplete(() -> complete(new LlmResponse(
                                text.toString(), 0, 0, model, "stop")))
                        .doOnError(error -> failed(error, text.toString()))
                        .doFinally(signal -> {
                            if (signal == SignalType.CANCEL) {
                                failed(new CancellationException("LLM stream cancelled"), text.toString());
                            }
                        });
            } catch (RuntimeException error) {
                failed(error, text.toString());
                throw error;
            }
        }
    }
}
