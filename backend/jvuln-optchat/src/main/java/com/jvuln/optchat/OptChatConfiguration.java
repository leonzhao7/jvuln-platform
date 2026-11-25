package com.jvuln.optchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.LlmCallerFactory;
import com.jvuln.llm.impl.LlmConfigProvider;
import com.jvuln.store.WorkspaceManager;
import com.jvuln.store.WorkspaceLifecycleHook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "jvuln.optchat", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(OptChatProperties.class)
public class OptChatConfiguration {
    @Bean
    @ConditionalOnMissingBean(OptChatCompressor.class)
    public OptChatCompressor optChatCompressor(LlmConfigProvider configs, LlmCallerFactory callers,
            ObjectMapper mapper, OptChatProperties options,
            @Value("${jvuln.llm.base-url:http://localhost:11434/v1}") String baseUrl,
            @Value("${jvuln.llm.api-key:}") String apiKey,
            @Value("${jvuln.llm.model:deepseek-coder}") String model,
            @Value("${jvuln.llm.endpoint:/v1/chat/completions}") String endpoint,
            @Value("classpath:optchat/compact.md") Resource prompt) throws IOException {
        String text;
        try (InputStream input = prompt.getInputStream()) {
            text = StreamUtils.copyToString(input, StandardCharsets.UTF_8);
        }
        return new LlmOptChatCompressor(configs, callers, mapper, options,
                new LlmConfigProvider.ActiveConfig(baseUrl, apiKey, model, endpoint), text);
    }

    @Bean
    public OptChatService optChatService(WorkspaceManager workspaceManager, ObjectMapper mapper,
                                         OptChatCompressor compressor, OptChatProperties options) {
        return new OptChatService(workspaceManager, mapper, compressor, options);
    }

    @Bean
    public OptChatHook optChatHook(OptChatService service, ObjectMapper mapper) {
        return new OptChatHook(service, mapper);
    }

    @Bean
    public WorkspaceLifecycleHook optChatWorkspaceLifecycle(OptChatService service) {
        return service::forget;
    }
}
