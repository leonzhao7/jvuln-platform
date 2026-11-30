package com.jvuln.store;

import com.jvuln.store.entity.ProxySettings;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProxySettingsServiceTest {

    @Test
    void preservesThePreviousLlmRetryBudgetWhenAnOlderClientChangesHttpRetries() {
        ProxySettings legacy = new ProxySettings();
        legacy.setHttpMaxRetries(4);
        AtomicReference<ProxySettings> persisted = new AtomicReference<>(legacy);
        ProxySettingsRepository repository = mock(ProxySettingsRepository.class);
        when(repository.findAll()).thenAnswer(ignored -> Collections.singletonList(persisted.get()));
        when(repository.save(any(ProxySettings.class))).thenAnswer(call -> {
            ProxySettings settings = call.getArgument(0);
            persisted.set(settings);
            return settings;
        });
        ProxySettingsService service = new ProxySettingsService(repository);
        ProxySettings update = new ProxySettings();
        update.setHttpMaxRetries(0);

        service.updateSettings(update);
        assertEquals(0, service.getSettings().getHttpMaxRetries());
        assertEquals(4, service.getSettings().getLlmMaxRetries());

        update = new ProxySettings();
        update.setLlmMaxRetries(2);
        service.updateSettings(update);
        assertEquals(0, service.getSettings().getHttpMaxRetries());
        assertEquals(2, service.getSettings().getLlmMaxRetries());
    }
}
