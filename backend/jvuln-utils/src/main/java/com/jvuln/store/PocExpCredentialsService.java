package com.jvuln.store;

import com.jvuln.store.entity.PocExpCredentials;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PocExpCredentialsService {

    private static final long SETTINGS_ID = 1L;

    private final PocExpCredentialsRepository repository;
    private final String environmentTavilyKey;
    private final String environmentMineruToken;

    public PocExpCredentialsService(PocExpCredentialsRepository repository,
                                    @Value("${jvuln.tavily.api-key:}") String tavilyKey,
                                    @Value("${jvuln.mineru.api-token:}") String mineruToken) {
        this.repository = repository;
        this.environmentTavilyKey = clean(tavilyKey);
        this.environmentMineruToken = clean(mineruToken);
    }

    @Transactional(readOnly = true)
    public String getTavilyApiKey() {
        PocExpCredentials saved = load();
        return firstConfigured(saved.getTavilyApiKey(), environmentTavilyKey);
    }

    @Transactional(readOnly = true)
    public String getMineruApiToken() {
        PocExpCredentials saved = load();
        return firstConfigured(saved.getMineruApiToken(), environmentMineruToken);
    }

    @Transactional(readOnly = true)
    public Status getStatus() {
        PocExpCredentials saved = load();
        return new Status(source(saved.getTavilyApiKey(), environmentTavilyKey),
                source(saved.getMineruApiToken(), environmentMineruToken));
    }

    @Transactional
    public Status update(String tavilyKey, boolean clearTavily,
                         String mineruToken, boolean clearMineru) {
        PocExpCredentials saved = repository.findById(SETTINGS_ID)
                .orElseGet(PocExpCredentials::new);
        saved.setId(SETTINGS_ID);
        saved.setTavilyApiKey(updatedValue(saved.getTavilyApiKey(), tavilyKey, clearTavily));
        saved.setMineruApiToken(updatedValue(saved.getMineruApiToken(), mineruToken, clearMineru));
        repository.save(saved);
        return new Status(source(saved.getTavilyApiKey(), environmentTavilyKey),
                source(saved.getMineruApiToken(), environmentMineruToken));
    }

    private PocExpCredentials load() {
        return repository.findById(SETTINGS_ID).orElseGet(PocExpCredentials::new);
    }

    private String updatedValue(String current, String incoming, boolean clear) {
        if (clear) return "";
        String value = clean(incoming);
        return value.isEmpty() ? clean(current) : value;
    }

    private String source(String saved, String environment) {
        if (!clean(saved).isEmpty()) return "database";
        return environment.isEmpty() ? "missing" : "environment";
    }

    private String firstConfigured(String preferred, String fallback) {
        String value = clean(preferred);
        return value.isEmpty() ? fallback : value;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    public static final class Status {
        private final String tavilySource;
        private final String mineruSource;

        Status(String tavilySource, String mineruSource) {
            this.tavilySource = tavilySource;
            this.mineruSource = mineruSource;
        }

        public String getTavilySource() { return tavilySource; }
        public String getMineruSource() { return mineruSource; }
        public boolean isTavilyConfigured() { return !"missing".equals(tavilySource); }
        public boolean isMineruConfigured() { return !"missing".equals(mineruSource); }
    }
}
