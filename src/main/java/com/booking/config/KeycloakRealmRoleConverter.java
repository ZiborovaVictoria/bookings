package com.booking.config;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Maps Keycloak realm roles to Spring Security authorities (spec section 8:
 * "verify the mapping of Keycloak realm roles to GrantedAuthority").
 * <p>
 * Roles are read exclusively from the Keycloak-standard
 * {@code realm_access.roles} claim - a role from any other claim is ignored
 * ("Do not trust roles from an arbitrary claim without an explicitly
 * configured converter").
 * Each realm role R becomes the authority {@code ROLE_R}, so
 * {@code @PreAuthorize("hasRole('ADMIN')")} works out of the box.
 * <p>
 * Standard OAuth2 scopes (claim {@code scope}) are additionally mapped to
 * {@code SCOPE_x} authorities. When the JWT carries no roles the caller still
 * authenticates (the subject is trusted as the organizer identity, e.g. a
 * plain USER without an explicit realm role), just with no ROLE_*
 * authorities - fine-grained rules then deny the sensitive operations.
 */
public class KeycloakRealmRoleConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private static final String REALM_ACCESS_CLAIM = "realm_access";
    private static final String ROLES_CLAIM = "roles";
    private static final String ROLE_PREFIX = "ROLE_";
    /**
     * Keycloak usernames are stable and human-readable; sub is an opaque UUID.
     */
    private static final String PREFERRED_USERNAME_CLAIM = "preferred_username";

    private final JwtGrantedAuthoritiesConverter scopesConverter = new JwtGrantedAuthoritiesConverter();

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>(extractRealmRoles(jwt));
        authorities.addAll(scopesConverter.convert(jwt));
        return new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                jwt, authorities, principalName(jwt));
    }

    /**
     * The organizer identity is the Keycloak username (spec section 8: "the
     * JWT contains the subject..."). Keycloak's sub is an opaque UUID, so the
     * stable preferred_username claim is used as the principal name; it falls
     * back to sub when the claim is absent.
     */
    private static String principalName(Jwt jwt) {
        String username = jwt.getClaimAsString(PREFERRED_USERNAME_CLAIM);
        return username != null && !username.isBlank() ? username : jwt.getSubject();
    }

    private Set<GrantedAuthority> extractRealmRoles(Jwt jwt) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();
        if (jwt.getClaim(REALM_ACCESS_CLAIM) instanceof Map<?, ?> realmAccess
                && realmAccess.get(ROLES_CLAIM) instanceof List<?> roles) {
            roles.stream()
                    .filter(role -> role instanceof String s && !s.isBlank())
                    .map(role -> new SimpleGrantedAuthority(ROLE_PREFIX + role))
                    .forEach(authorities::add);
        }
        return authorities;
    }
}
