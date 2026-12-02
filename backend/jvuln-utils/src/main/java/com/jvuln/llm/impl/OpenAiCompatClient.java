package com.jvuln.llm.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCall;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.LlmCallHooks;
import com.jvuln.llm.LlmClient;
import com.jvuln.llm.LlmContextHook;
import com.jvuln.llm.LlmConversationContext;
import com.jvuln.llm.LlmJsonCompletion;
import com.jvuln.llm.LlmProtocolCaller;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.PromptManager;
import com.jvuln.util.RequestLogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.Collections;
import java.util.List;

@Component
public class OpenAiCompatClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatClient.class);

    private final LlmConfigProvider configProvider;
    private final LlmCallerFactory callerFactory;
    private final ObjectMapper mapper;
    private final PromptManager promptManager;
    private final String fallbackBaseUrl;
    private final String fallbackApiKey;
    private final String fallbackModel;
    private final String fallbackEndpoint;
    private LlmCallHooks contextHooks = new LlmCallHooks(Collections.emptyList());

    public OpenAiCompatClient(
            LlmConfigProvider configProvider,
            LlmCallerFactory callerFactory,
            ObjectMapper mapper,
            PromptManager promptManager,
            @Value("${jvuln.llm.base-url:http://localhost:11434/v1}") String fallbackBaseUrl,
            @Value("${jvuln.llm.api-key:}") String fallbackApiKey,
            @Value("${jvuln.llm.model:deepseek-coder}") String fallbackModel,
            @Value("${jvuln.llm.endpoint:/v1/chat/completions}") String fallbackEndpoint) {
        this.configProvider = configProvider;
        this.callerFactory = callerFactory;
        this.mapper = mapper;
        this.promptManager = promptManager;
        this.fallbackBaseUrl = fallbackBaseUrl;
        this.fallbackApiKey = fallbackApiKey;
        this.fallbackModel = fallbackModel;
        this.fallbackEndpoint = fallbackEndpoint;
    }

    @Autowired(required = false)
    public void setContextHooks(List<LlmContextHook> hooks) {
        this.contextHooks = new LlmCallHooks(hooks);
    }

    @Override
    public LlmResponse chat(LlmRequest request) {
        return chat(activeConfig(), request);
    }

    public LlmResponse chat(LlmConfigProvider.ActiveConfig config, LlmRequest request) {
        LlmResponse response = call(config, request);
        if (LlmJsonCompletion.needsRecovery(request, response)
                && !Thread.currentThread().isInterrupted()) {
            log.info("LLM requested unavailable tools; requesting the required JSON once");
            RequestLogContext.logMessage(
                    "LLM requested unavailable tools; retrying JSON completion once");
            return call(config, LlmJsonCompletion.recoveryRequest(request, response));
        }
        return response;
    }

    private LlmResponse call(LlmConfigProvider.ActiveConfig config, LlmRequest request) {
        LlmProtocolCaller caller = callerFactory.createCaller(config, mapper);
        log.debug("Calling {} via {}", config.getModel(), config.getEndpoint());
        LlmCallHooks.Invocation invocation = contextHooks.begin(resolveCall(request), config.getModel());
        try {
            LlmResponse response = caller.chat(invocation.getCall());
            invocation.complete(response);
            return response;
        } catch (RuntimeException error) {
            invocation.failed(error, "");
            throw error;
        }
    }

    @Override
    public Flux<String> chatStream(LlmRequest request) {
        LlmConfigProvider.ActiveConfig config = activeConfig();
        LlmProtocolCaller caller = callerFactory.createCaller(config, mapper);
        log.debug("Streaming {} via {}", config.getModel(), config.getEndpoint());
        LlmCall call = resolveCall(request);
        if (!contextHooks.hasHooks()) return caller.chatStream(call);
        LlmConversationContext.Snapshot context = LlmConversationContext.capture();
        return Flux.defer(() -> {
            try (LlmConversationContext.Scope ignored = context.bind()) {
                LlmCallHooks.Invocation invocation = contextHooks.begin(call, config.getModel());
                return invocation.stream(() -> caller.chatStream(invocation.getCall()), config.getModel());
            }
        });
    }

    private LlmCall resolveCall(LlmRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("LLM request is required");
        }
        return new LlmCall(request, promptManager.resolve(request.getStage()));
    }

    private LlmConfigProvider.ActiveConfig activeConfig() {
        LlmConfigProvider.ActiveConfig config = configProvider.getActive();
        if (config != null) {
            return config;
        }
        return new LlmConfigProvider.ActiveConfig(
                fallbackBaseUrl, fallbackApiKey, fallbackModel, fallbackEndpoint);
    }
}
