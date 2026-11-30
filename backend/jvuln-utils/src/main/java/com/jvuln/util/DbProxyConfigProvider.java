package com.jvuln.util;

import com.jvuln.store.ProxySettingsService;
import com.jvuln.store.entity.ProxySettings;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
public class DbProxyConfigProvider {

    public enum ProxyType { SOCKS5, SOCKS4, HTTP, NONE }
    public enum Scope { LLM, URL }

    private final ProxySettingsService settingsService;

    public DbProxyConfigProvider(ProxySettingsService settingsService) {
        this.settingsService = settingsService;
    }

    public RuntimeProxyConfig getProxyConfig(Scope scope) {
        ProxySettings settings = settingsService.getSettings();
        int urlConnect = settings.getUrlConnectTimeout();
        Integer llmConnect = settings.getLlmConnectTimeout();
        boolean llm = scope == Scope.LLM;
        return new RuntimeProxyConfig(llm && llmConnect != null && llmConnect > 0 ? llmConnect : urlConnect,
                llm ? settings.getLlmTimeout() : settings.getUrlReadTimeout(),
                llm ? settings.getLlmMaxRetries() : settings.getHttpMaxRetries(), resolveProxy(settings, scope));
    }

    public static ProxyRoute resolveProxy(ProxySettings settings, Scope scope) {
        String llmType = normalize(settings.getLlmProxyType());
        if (scope == Scope.LLM && !llmType.isEmpty() && !"INHERIT".equals(llmType)) {
            return ProxyRoute.configured(llmType, settings.getLlmProxyHost(), settings.getLlmProxyPort());
        }
        if (!includesScope(settings.getProxyScope(), scope)) return ProxyRoute.DIRECT;
        return ProxyRoute.configured(normalize(settings.getProxyType()), settings.getProxyHost(), settings.getProxyPort());
    }

    private static boolean includesScope(String value, Scope scope) {
        String normalized = normalize(value);
        if (normalized.isEmpty() || "ALL".equals(normalized)) return true;
        for (String token : normalized.split("[,\\s]+")) {
            if (scope.name().equals(token)) return true;
        }
        return false;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    public static final class ProxyRoute {
        private static final ProxyRoute DIRECT = new ProxyRoute(ProxyType.NONE, null, 0);

        private final ProxyType type;
        private final String host;
        private final int port;

        private ProxyRoute(ProxyType type, String host, int port) {
            this.type = type;
            this.host = host;
            this.port = port;
        }

        private static ProxyRoute configured(String value, String host, Integer port) {
            if (value.isEmpty() || "NONE".equals(value)) return DIRECT;
            ProxyType type;
            try {
                type = ProxyType.valueOf(value);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("代理类型无效", e);
            }
            if (host == null || host.trim().isEmpty()) throw new IllegalArgumentException("代理主机未配置");
            if (port == null || port < 1 || port > 65535) throw new IllegalArgumentException("代理端口必须为 1–65535");
            return new ProxyRoute(type, host.trim(), port);
        }

        public boolean isEnabled() { return type != ProxyType.NONE; }
        public ProxyType getType() { return type; }
        public String getHost() { return host; }
        public int getPort() { return port; }
    }

    public static final class RuntimeProxyConfig {
        private final int connectTimeout;
        private final int readTimeout;
        private final int httpMaxRetries;
        private final ProxyRoute proxy;

        private RuntimeProxyConfig(int connectTimeout, int readTimeout, int httpMaxRetries, ProxyRoute proxy) {
            this.connectTimeout = connectTimeout;
            this.readTimeout = readTimeout;
            this.httpMaxRetries = httpMaxRetries;
            this.proxy = proxy;
        }

        public static RuntimeProxyConfig direct(int connectTimeout, int readTimeout, int retries) {
            return new RuntimeProxyConfig(connectTimeout, readTimeout, retries, ProxyRoute.DIRECT);
        }

        public ProxyRoute getProxy() { return proxy; }
        public int getConnectTimeout() { return connectTimeout; }
        public int getReadTimeout() { return readTimeout; }
        public int getHttpMaxRetries() { return httpMaxRetries; }
    }
}
