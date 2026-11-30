package com.jvuln.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.llm.util.HttpUtil;
import org.springframework.stereotype.Component;

@Component
public class LlmCallerFactory {

    private final LlmAuditLogger auditLogger;
    private final HttpUtil http;

    public LlmCallerFactory(LlmAuditLogger auditLogger, HttpUtil http) {
        this.auditLogger = auditLogger;
        this.http = http == null ? HttpUtil.defaults() : http;
    }

    public LlmProtocolCaller createCaller(LlmConfigProvider.ActiveConfig config,
                                          ObjectMapper mapper) {
        if (config == null) {
            throw new IllegalArgumentException("LLM config is required");
        }
        if (mapper == null) {
            throw new IllegalArgumentException("ObjectMapper is required");
        }
        LlmEndpoint endpoint = LlmEndpoint.fromPath(config.getEndpoint());
        switch (endpoint) {
            case CHAT_COMPLETIONS:
                return new ChatCaller(config, mapper, auditLogger, http);
            case RESPONSES:
                return new ResponsesCaller(config, mapper, auditLogger, http);
            case MESSAGES:
                return new MessagesCaller(config, mapper, auditLogger, http);
            default:
                throw new IllegalArgumentException("Unsupported LLM endpoint: " + config.getEndpoint());
        }
    }
}
