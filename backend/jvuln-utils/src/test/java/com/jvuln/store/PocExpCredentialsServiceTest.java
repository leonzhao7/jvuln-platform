package com.jvuln.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.entity.PocExpCredentials;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PocExpCredentialsServiceTest {

    private final PocExpCredentialsRepository repository = mock(PocExpCredentialsRepository.class);

    @Test
    void blankValuesKeepSavedKeysAndClearFallsBackToEnvironment() {
        PocExpCredentials saved = new PocExpCredentials();
        saved.setTavilyApiKey("saved-tavily");
        saved.setMineruApiToken("saved-mineru");
        when(repository.findById(1L)).thenReturn(Optional.of(saved));
        when(repository.save(any(PocExpCredentials.class))).thenAnswer(call -> call.getArgument(0));
        PocExpCredentialsService service = new PocExpCredentialsService(
                repository, "env-tavily", "env-mineru");

        PocExpCredentialsService.Status status = service.update("", false, null, true);

        assertEquals("saved-tavily", service.getTavilyApiKey());
        assertEquals("env-mineru", service.getMineruApiToken());
        assertEquals("database", status.getTavilySource());
        assertEquals("environment", status.getMineruSource());
        assertTrue(status.isTavilyConfigured());
        assertTrue(status.isMineruConfigured());
        verify(repository).save(saved);
    }

    @Test
    void statusReportsMissingCredentials() {
        when(repository.findById(1L)).thenReturn(Optional.empty());
        PocExpCredentialsService service = new PocExpCredentialsService(repository, "", "");

        PocExpCredentialsService.Status status = service.getStatus();

        assertEquals("missing", status.getTavilySource());
        assertEquals("missing", status.getMineruSource());
        assertFalse(status.isTavilyConfigured());
        assertFalse(status.isMineruConfigured());
    }

    @Test
    void savedAndReplacedCredentialsAreAvailableWithoutRecreatingTheService() throws Exception {
        AtomicReference<PocExpCredentials> stored = new AtomicReference<>();
        when(repository.findById(1L)).thenAnswer(call -> Optional.ofNullable(stored.get()));
        when(repository.save(any(PocExpCredentials.class))).thenAnswer(call -> {
            PocExpCredentials saved = call.getArgument(0);
            stored.set(saved);
            return saved;
        });
        PocExpCredentialsService service = new PocExpCredentialsService(repository, "", "");
        assertEquals("", service.getTavilyApiKey());

        service.update(" tavily-secret ", false, " mineru-secret ", false);

        assertEquals("tavily-secret", service.getTavilyApiKey());
        assertEquals("mineru-secret", service.getMineruApiToken());
        service.update("new-tavily-secret", false, "", false);
        assertEquals("new-tavily-secret", service.getTavilyApiKey());
        assertEquals("mineru-secret", service.getMineruApiToken());
        ObjectMapper mapper = new ObjectMapper();
        JsonNode status = mapper.valueToTree(service.getStatus());
        assertTrue(status.path("tavilyConfigured").asBoolean());
        assertEquals("database", status.path("mineruSource").asText());
        assertFalse(status.has("tavilyApiKey"));
        assertFalse(status.has("mineruApiToken"));
        String entityJson = mapper.writeValueAsString(stored.get());
        assertFalse(entityJson.contains("secret"));

        service.update(null, true, null, true);
        assertEquals("", service.getTavilyApiKey());
        assertEquals("", service.getMineruApiToken());
        assertFalse(service.getStatus().isTavilyConfigured());
    }
}
