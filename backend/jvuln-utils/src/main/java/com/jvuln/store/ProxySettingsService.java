package com.jvuln.store;

import com.jvuln.store.entity.ProxySettings;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProxySettingsService {

    private final ProxySettingsRepository repository;

    public ProxySettingsService(ProxySettingsRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public ProxySettings getSettings() {
        return repository.findAll().stream()
                .findFirst()
                .map(ProxySettingsService::effectiveSettings)
                .orElseGet(() -> effectiveSettings(new ProxySettings()));
    }

    @Transactional
    public ProxySettings updateSettings(ProxySettings settings) {
        ProxySettings existing = repository.findAll().stream()
                .findFirst()
                .orElse(null);

        if (existing != null) {
            settings.setId(existing.getId());
            if (settings.getHttpMaxRetries() == null) {
                settings.setHttpMaxRetries(existing.getHttpMaxRetries());
            }
            if (settings.getLlmMaxRetries() == null) {
                settings.setLlmMaxRetries(retryCount(existing.getLlmMaxRetries(), existing.getHttpMaxRetries()));
            }
        }
        return repository.save(effectiveSettings(settings));
    }

    private static ProxySettings effectiveSettings(ProxySettings settings) {
        if (settings.getUrlConnectTimeout() == null || settings.getUrlConnectTimeout() <= 0) {
            settings.setUrlConnectTimeout(ProxySettings.DEFAULT_URL_CONNECT_TIMEOUT);
        }
        if (settings.getUrlReadTimeout() == null || settings.getUrlReadTimeout() <= 0) {
            settings.setUrlReadTimeout(ProxySettings.DEFAULT_URL_READ_TIMEOUT);
        }
        if (settings.getLlmTimeout() == null || settings.getLlmTimeout() <= 0) {
            settings.setLlmTimeout(ProxySettings.DEFAULT_LLM_TIMEOUT);
        }
        settings.setHttpMaxRetries(retryCount(settings.getHttpMaxRetries(), null));
        settings.setLlmMaxRetries(retryCount(settings.getLlmMaxRetries(), settings.getHttpMaxRetries()));
        return settings;
    }

    private static int retryCount(Integer configured, Integer legacy) {
        if (configured != null) return configured;
        return legacy == null ? ProxySettings.DEFAULT_HTTP_MAX_RETRIES : legacy;
    }
}
