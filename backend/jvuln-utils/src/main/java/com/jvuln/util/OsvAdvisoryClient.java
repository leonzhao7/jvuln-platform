package com.jvuln.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.llm.util.HttpUtil;
import com.jvuln.store.model.CveIntelligence.MavenCoordinate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/** Reads OSV records and their verified GHSA aliases to recover Maven package facts. */
public final class OsvAdvisoryClient {
    private static final Logger log = LoggerFactory.getLogger(OsvAdvisoryClient.class);
    private static final String VULNS = "https://api.osv.dev/v1/vulns/";
    private static final int MAX_ALIAS_LOOKUPS = 3;

    private final HttpUtil.Client webClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public OsvAdvisoryClient(HttpUtil http) {
        webClient = http.client(builder -> builder.filter(RequestLogContext.webRequestFilter()));
    }

    public String fetch(String advisoryId) {
        String primary = get(advisoryId);
        JsonNode root;
        try {
            root = mapper.readTree(primary);
        } catch (Exception e) {
            return primary;
        }
        if (root == null || mavenPackage(root).isPresent()) return primary;

        Set<String> attempted = new LinkedHashSet<>();
        for (JsonNode alias : root.path("aliases")) {
            String id = alias.asText("");
            if (!id.matches("GHSA-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}") || !attempted.add(id)) continue;
            if (attempted.size() > MAX_ALIAS_LOOKUPS) break;
            try {
                String raw = get(id);
                JsonNode candidate = mapper.readTree(raw);
                if (candidate == null || !id.equals(candidate.path("id").asText())
                        || !hasAlias(candidate, advisoryId)) continue;
                if (mavenPackage(candidate).isPresent()) {
                    log.info("OSV: resolved Maven package for {} through alias {}", advisoryId, id);
                    return raw;
                }
            } catch (Exception e) {
                log.warn("OSV: alias {} lookup failed for {}: {}", id, advisoryId, e.getMessage());
            }
        }
        return primary;
    }

    public Optional<MavenCoordinate> resolveMavenCoordinate(String cveId) throws Exception {
        Optional<JsonNode> affected = mavenPackage(mapper.readTree(fetch(cveId)));
        return affected.map(item -> {
            String name = item.path("package").path("name").asText();
            int separator = name.indexOf(':');
            return new MavenCoordinate(name.substring(0, separator), name.substring(separator + 1));
        });
    }

    public static Optional<JsonNode> mavenPackage(JsonNode advisory) {
        if (advisory == null) return Optional.empty();
        for (JsonNode item : advisory.path("affected")) {
            JsonNode pkg = item.path("package");
            String name = pkg.path("name").asText("");
            int separator = name.indexOf(':');
            if ("Maven".equalsIgnoreCase(pkg.path("ecosystem").asText(""))
                    && separator > 0 && separator < name.length() - 1) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }

    private boolean hasAlias(JsonNode advisory, String id) {
        for (JsonNode alias : advisory.path("aliases")) {
            if (id.equals(alias.asText())) return true;
        }
        return false;
    }

    private String get(String id) {
        return webClient.execute(client -> client.get().uri(VULNS + id)
                .retrieve().bodyToMono(String.class));
    }
}
