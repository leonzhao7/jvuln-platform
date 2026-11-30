package com.jvuln.controller;

import com.jvuln.store.ProxySettingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

@RestController
class HttpPolicyController {

    private final ProxySettingsService settings;
    private final int browserTimeout;

    HttpPolicyController(ProxySettingsService settings,
                         @Value("${jvuln.http.browser-timeout-ms:300000}") int browserTimeout) {
        if (browserTimeout < 1) throw new IllegalArgumentException("Browser HTTP timeout must be positive");
        this.settings = settings;
        this.browserTimeout = browserTimeout;
    }

    @GetMapping("/api/http-policy")
    ResponseEntity<Map<String, Integer>> httpPolicy() {
        Map<String, Integer> policy = new HashMap<>();
        policy.put("timeoutMs", browserTimeout);
        policy.put("maxRetries", settings.getSettings().getHttpMaxRetries());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(policy);
    }
}
