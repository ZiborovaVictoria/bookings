package com.booking.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the security configuration pieces that are cheap to verify
 * without a Keycloak container (spec section 8): realm-role mapping, audience
 * validator, problem+json security responses, SecurityProperties
 * normalization and the disabled-auth fallback chain.
 */
class SecurityConfigTest {

    private static Jwt jwt(Map<String, Object> claims) {
        return new Jwt("token-value", Instant.parse("2026-06-01T10:00:00Z"),
                Instant.parse("2026-06-01T11:00:00Z"), Map.of("alg", "RS256"), claims);
    }

    // ------------------------------------------------------------------
    // KeycloakRealmRoleConverter
    // ------------------------------------------------------------------

    @Test
    void converterMapsRealmRolesToRoleAuthoritiesAndUsesUsernameAsPrincipal() {
        KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();
        var token = converter.convert(jwt(Map.of(
                "sub", "43c134a4-2950-4ba7-9a21-2ee6cc68426e",
                "preferred_username", "alice",
                "realm_access", Map.of("roles", List.of("USER", "admin")))));

        assertThat(token.getName()).isEqualTo("alice");
        assertThat(token.getAuthorities())
                .extracting(Object::toString)
                .contains("ROLE_USER", "ROLE_admin");
    }

    @Test
    void converterFallsBackToSubAndIgnoresForeignRoleClaims() {
        KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();
        // roles in a custom claim are ignored (spec section 8: "Do not trust
        // roles from an arbitrary claim without an explicitly configured
        // converter")
        var token = converter.convert(jwt(Map.of(
                "sub", "subject-42",
                "custom_roles", List.of("ADMIN"))));

        assertThat(token.getName()).isEqualTo("subject-42");
        assertThat(token.getAuthorities()).isEmpty();
    }

    @Test
    void converterAddsScopeAuthorities() {
        KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();
        var token = converter.convert(jwt(Map.of(
                "sub", "subject-42",
                "scope", "openid profile")));

        assertThat(token.getAuthorities())
                .extracting(Object::toString)
                .contains("SCOPE_openid", "SCOPE_profile");
    }

    // ------------------------------------------------------------------
    // Audience validator (SecurityConfig.audienceValidator)
    // ------------------------------------------------------------------

    @Test
    void audienceValidatorAcceptsMatchingAudience() throws Exception {
        var method = SecurityConfig.class.getDeclaredMethod("audienceValidator", String.class);
        method.setAccessible(true);
        var validator = (org.springframework.security.oauth2.core.OAuth2TokenValidator<Jwt>)
                method.invoke(null, "booking-api");

        OAuth2TokenValidatorResult result = validator.validate(
                jwt(Map.of("aud", List.of("booking-api"))));
        assertThat(result.getErrors()).isEmpty();
    }

    @Test
    void audienceValidatorRejectsMissingAudience() throws Exception {
        var method = SecurityConfig.class.getDeclaredMethod("audienceValidator", String.class);
        method.setAccessible(true);
        var validator = (org.springframework.security.oauth2.core.OAuth2TokenValidator<Jwt>)
                method.invoke(null, "booking-api");

        OAuth2TokenValidatorResult result = validator.validate(
                jwt(Map.of("aud", List.of("other-api"))));
        assertThat(result.getErrors()).hasSize(1);
        assertThat(result.getErrors().iterator().next().getDescription()).contains("booking-api");
    }

    // ------------------------------------------------------------------
    // Problem+json security responses
    // ------------------------------------------------------------------

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void authenticationEntryPointWritesProblemJson401() throws Exception {
        var entryPoint = new SecurityConfig.ProblemJsonAuthenticationEntryPoint();
        MockHttpServletResponse response = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest(), response,
                new AuthenticationException("bad token") {});

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).contains("application/problem+json");
        var body = MAPPER.readTree(response.getContentAsString());
        assertThat(body.get("status").asInt()).isEqualTo(401);
        assertThat(body.get("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.get("message").asText()).isNotBlank();
        assertThat(body.get("traceId").asText()).isNotBlank();
        assertThat(body.get("timestamp").asText()).isNotBlank();
    }

    @Test
    void accessDeniedHandlerWritesProblemJson403() throws Exception {
        var handler = new SecurityConfig.ProblemJsonAccessDeniedHandler();
        MockHttpServletResponse response = new MockHttpServletResponse();
        handler.handle(new MockHttpServletRequest(), response, new AccessDeniedException("nope"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).contains("application/problem+json");
        var body = MAPPER.readTree(response.getContentAsString());
        assertThat(body.get("status").asInt()).isEqualTo(403);
        assertThat(body.get("code").asText()).isEqualTo("FORBIDDEN");
    }

    // ------------------------------------------------------------------
    // SecurityProperties
    // ------------------------------------------------------------------

    @Test
    void securityPropertiesNormalizesBlankValuesAndDerivesJwtEnabled() {
        var disabled = new SecurityProperties("  ", "  ");
        assertThat(disabled.issuerUri()).isNull();
        assertThat(disabled.audience()).isNull();
        assertThat(disabled.jwtEnabled()).isFalse();

        var enabled = new SecurityProperties("https://kc.example.org/realms/booking", "booking-api");
        assertThat(enabled.jwtEnabled()).isTrue();

        var issuerOnly = new SecurityProperties("https://kc.example.org/realms/booking", null);
        assertThat(issuerOnly.jwtEnabled()).isTrue();
        assertThat(issuerOnly.audience()).isNull();
    }

    // ------------------------------------------------------------------
    // Disabled-auth fallback chain (permit-all)
    // ------------------------------------------------------------------

    @Test
    void permitAllChainPermitsAnonymousRequestsWhenIssuerIsBlank() throws Exception {
        SecurityConfig config = new SecurityConfig();
        SecurityProperties properties = new SecurityProperties("", "");
        KeycloakRealmRoleConverter roleConverter = new KeycloakRealmRoleConverter();
        var entryPoint = new SecurityConfig.ProblemJsonAuthenticationEntryPoint();
        var accessDeniedHandler = new SecurityConfig.ProblemJsonAccessDeniedHandler();

        HttpSecurity http = org.mockito.Mockito.mock(HttpSecurity.class,
                org.mockito.Mockito.RETURNS_SELF);
        config.securityFilterChain(http, properties, roleConverter, entryPoint, accessDeniedHandler);

        // Disabled-auth mode: no oauth2ResourceServer wiring at all.
        org.mockito.Mockito.verify(http, org.mockito.Mockito.never())
                .oauth2ResourceServer(org.mockito.Mockito.any());
        org.mockito.Mockito.verify(http, org.mockito.Mockito.never())
                .exceptionHandling(org.mockito.Mockito.any());
    }

    @Test
    void jwtChainWiresResourceServerWhenIssuerIsConfigured() throws Exception {
        SecurityConfig config = new SecurityConfig();
        SecurityProperties properties = new SecurityProperties("https://kc.example.org/realms/booking", null);
        KeycloakRealmRoleConverter roleConverter = new KeycloakRealmRoleConverter();
        var entryPoint = new SecurityConfig.ProblemJsonAuthenticationEntryPoint();
        var accessDeniedHandler = new SecurityConfig.ProblemJsonAccessDeniedHandler();

        HttpSecurity http = org.mockito.Mockito.mock(HttpSecurity.class,
                org.mockito.Mockito.RETURNS_SELF);
        config.securityFilterChain(http, properties, roleConverter, entryPoint, accessDeniedHandler);

        // JWT mode: the resource server is wired with the role converter and
        // the problem+json handlers.
        org.mockito.Mockito.verify(http).oauth2ResourceServer(org.mockito.Mockito.any());
        org.mockito.Mockito.verify(http).exceptionHandling(org.mockito.Mockito.any());
    }

    // ------------------------------------------------------------------
    // JWT decoder wiring
    // ------------------------------------------------------------------

    @Test
    void jwtDecoderIsConditionalBean() throws Exception {
        // The @ConditionalOnExpression guards bean creation; the method itself
        // is only invoked with a configured issuer (integration tests cover
        // the live path). Here we assert the annotation drives the condition.
        var annotation = SecurityConfig.class.getDeclaredMethod("jwtDecoder", SecurityProperties.class)
                .getAnnotation(org.springframework.boot.autoconfigure.condition.ConditionalOnExpression.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.value()).contains("issuer-uri");
    }

    private static final String ISSUER = "https://kc.example.org/realms/booking";

    /** The validator jwtDecoder() installs, captured without contacting an issuer. */
    @SuppressWarnings("unchecked")
    private static OAuth2TokenValidator<Jwt> installedValidator(String audience) {
        NimbusJwtDecoder decoder = mock(NimbusJwtDecoder.class);
        try (MockedStatic<JwtDecoders> decoders = mockStatic(JwtDecoders.class)) {
            decoders.when(() -> JwtDecoders.fromIssuerLocation(ISSUER)).thenReturn(decoder);
            assertThat(new SecurityConfig().jwtDecoder(new SecurityProperties(ISSUER, audience)))
                    .isSameAs(decoder);
        }
        ArgumentCaptor<OAuth2TokenValidator<Jwt>> captor =
                ArgumentCaptor.forClass((Class) OAuth2TokenValidator.class);
        verify(decoder).setJwtValidator(captor.capture());
        return captor.getValue();
    }

    private static Jwt liveToken(String issuer, String audience, Instant expiresAt) {
        return Jwt.withTokenValue("token").header("alg", "RS256")
                .issuer(issuer).audience(List.of(audience))
                .issuedAt(expiresAt.minusSeconds(3600)).expiresAt(expiresAt).build();
    }

    @Test
    void decoderWithAudienceChecksIssuerExpiryAndAudience() {
        OAuth2TokenValidator<Jwt> validator = installedValidator("booking-api");
        Instant valid = Instant.now().plusSeconds(600);

        assertThat(validator.validate(liveToken(ISSUER, "booking-api", valid)).hasErrors()).isFalse();
        assertThat(validator.validate(liveToken(ISSUER, "other-api", valid)).getErrors()).hasSize(1);
        assertThat(validator.validate(liveToken("https://evil.example.org", "booking-api", valid))
                .getErrors()).hasSize(1);
        assertThat(validator.validate(liveToken(ISSUER, "booking-api", Instant.now().minusSeconds(600)))
                .getErrors()).hasSize(1);
        // Failures of both validators are reported together.
        assertThat(validator.validate(liveToken("https://evil.example.org", "other-api", valid))
                .getErrors()).hasSize(2);
    }

    @Test
    void decoderWithoutAudienceStillChecksIssuerAndExpiry() {
        OAuth2TokenValidator<Jwt> validator = installedValidator(null);
        Instant valid = Instant.now().plusSeconds(600);

        assertThat(validator.validate(liveToken(ISSUER, "any-api", valid)).hasErrors()).isFalse();
        assertThat(validator.validate(liveToken("https://evil.example.org", "any-api", valid))
                .hasErrors()).isTrue();
        assertThat(validator.validate(liveToken(ISSUER, "any-api", Instant.now().minusSeconds(600)))
                .hasErrors()).isTrue();
    }

    @Test
    void decoderRejectsTokenWithoutAudienceClaim() {
        Jwt token = Jwt.withTokenValue("token").header("alg", "RS256").issuer(ISSUER)
                .expiresAt(Instant.now().plusSeconds(600)).build();

        assertThat(installedValidator("booking-api").validate(token).getErrors()).hasSize(1);
    }

    // ------------------------------------------------------------------
    // Malformed claims and broken connections
    // ------------------------------------------------------------------

    @Test
    void converterIgnoresMalformedRolesAndBlankUsername() {
        KeycloakRealmRoleConverter converter = new KeycloakRealmRoleConverter();

        var mixed = converter.convert(jwt(Map.of("sub", "subject-42", "preferred_username", " ",
                "realm_access", Map.of("roles", List.of("USER", " ", 42)))));
        assertThat(mixed.getName()).isEqualTo("subject-42");
        assertThat(mixed.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_USER");

        for (Object realmAccess : List.of(Map.of(), Map.of("roles", "ADMIN"), "ADMIN")) {
            var token = converter.convert(jwt(Map.of("sub", "subject-42", "realm_access", realmAccess)));
            assertThat(token.getAuthorities()).isEmpty();
        }
    }

    @Test
    void problemWriterSwallowsBrokenConnection() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenThrow(new IOException("connection reset"));

        assertThatCode(() -> new SecurityConfig.ProblemJsonAccessDeniedHandler()
                .handle(new MockHttpServletRequest(), response, new AccessDeniedException("nope")))
                .doesNotThrowAnyException();
        verify(response).setStatus(403);
    }
}
