package com.miniride.server.security;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** miniride.auth.api-keys: api key -> which app (role) it belongs to. */
@ConfigurationProperties(prefix = "miniride.auth")
public record AuthProperties(Map<String, Role> apiKeys) {
    public AuthProperties {
        apiKeys = apiKeys == null ? Map.of() : Map.copyOf(apiKeys);
    }
}
