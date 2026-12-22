package com.booking.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OAuth2 resource server settings (spec section 8): issuer URI and audience
 * are supplied via environment variables, never hardcoded. When
 * {@code issuerUri} is blank the application runs in disabled-auth mode
 * (permit-all filter chain), which keeps local MVP runs and contract-only
 * tests working without a Keycloak instance.
 *
 * @param issuerUri OIDC issuer URI of the Keycloak realm, e.g.
 *                  https://keycloak.example.org/realms/booking; blank or null
 *                  disables JWT authentication entirely
 * @param audience  expected "aud" claim; null/blank skips audience validation
 */
@ConfigurationProperties(prefix = "security.oauth2")
public record SecurityProperties(String issuerUri, String audience) {

    public SecurityProperties {
        if (issuerUri != null && issuerUri.isBlank()) {
            issuerUri = null;
        }
        if (audience != null && audience.isBlank()) {
            audience = null;
        }
    }

    /**
     * Whether JWT authentication is active. Drives the filter-chain choice in
     * {@link SecurityConfig}.
     */
    public boolean jwtEnabled() {
        return issuerUri != null;
    }
}
