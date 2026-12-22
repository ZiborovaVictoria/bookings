
package com.booking.config;

import com.booking.web.error.ErrorCode;
import com.booking.web.error.ProblemJson;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;
import java.util.ArrayList;

/**
 * OAuth2 resource server security:
 * stateless REST, JWT bearer tokens issued by Keycloak,
 * realm roles mapped to ROLE_* authorities.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
class SecurityConfig {

    private static final Logger log =
            LoggerFactory.getLogger(SecurityConfig.class);

    private static final String ACTUATOR_HEALTH = "/actuator/health/**";
    private static final String API_DOCS = "/v3/api-docs/**";
    private static final String SWAGGER_UI = "/swagger-ui/**";

    /**
     * OpenAPI configuration for Swagger UI.
     * Defines HTTP Bearer JWT authentication.
     */
    @Bean
    OpenAPI customOpenAPI() {
        return new OpenAPI()
                .components(new Components()
                        .addSecuritySchemes(
                                "bearerAuth",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description(
                                                "JWT bearer token issued by Keycloak"
                                        )
                        )
                );
    }

    /**
     * Filter chain with JWT authentication.
     * If issuer URI is not configured, authentication is disabled.
     */
    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            SecurityProperties properties,
            KeycloakRealmRoleConverter roleConverter,
            ProblemJsonAuthenticationEntryPoint entryPoint,
            ProblemJsonAccessDeniedHandler accessDeniedHandler
    ) throws Exception {

        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS
                        )
                )
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(ACTUATOR_HEALTH).permitAll();
                    auth.requestMatchers(API_DOCS, SWAGGER_UI).permitAll();

                    if (properties.jwtEnabled()) {
                        auth.requestMatchers("/actuator/**")
                                .hasRole("ADMIN");
                        auth.anyRequest().authenticated();
                    } else {
                        auth.anyRequest().permitAll();
                    }
                });

        if (properties.jwtEnabled()) {
            http
                    .exceptionHandling(exceptions -> exceptions
                            .authenticationEntryPoint(entryPoint)
                            .accessDeniedHandler(accessDeniedHandler)
                    )
                    .oauth2ResourceServer(oauth2 -> oauth2
                            .authenticationEntryPoint(entryPoint)
                            .accessDeniedHandler(accessDeniedHandler)
                            .jwt(jwt -> {
                                jwt.decoder(jwtDecoder(properties));
                                jwt.jwtAuthenticationConverter(roleConverter);
                            })
                    );

            log.info(
                    "JWT authentication enabled against issuer {}",
                    properties.issuerUri()
            );
        } else {
            log.info(
                    "Authentication disabled: security.oauth2.issuer-uri "
                            + "is not configured, all requests are permitted"
            );
        }

        return http.build();
    }

    /**
     * JWT decoder bound to the Keycloak realm's OIDC discovery document,
     * with issuer validation and optional audience validation.
     */
    @Bean
    @ConditionalOnExpression(
            "'${security.oauth2.issuer-uri:}'.length() > 0"
    )
    JwtDecoder jwtDecoder(SecurityProperties properties) {

        NimbusJwtDecoder decoder =
                (NimbusJwtDecoder) JwtDecoders.fromIssuerLocation(
                        properties.issuerUri()
                );

        OAuth2TokenValidator<Jwt> issuerValidator =
                JwtValidators.createDefaultWithIssuer(
                        properties.issuerUri()
                );

        if (properties.audience() == null) {
            decoder.setJwtValidator(issuerValidator);
        } else {
            decoder.setJwtValidator(
                    allOf(
                            issuerValidator,
                            audienceValidator(properties.audience())
                    )
            );
        }

        return decoder;
    }

    /**
     * Audience check on the "aud" claim.
     */
    private static OAuth2TokenValidator<Jwt> audienceValidator(
            String expectedAudience
    ) {
        return jwt -> {
            if (jwt.getAudience() != null
                    && jwt.getAudience().contains(expectedAudience)) {
                return OAuth2TokenValidatorResult.success();
            }

            return OAuth2TokenValidatorResult.failure(
                    new org.springframework.security.oauth2.core.OAuth2Error(
                            "invalid_token",
                            "The audience claim %s is not present in %s"
                                    .formatted(
                                            expectedAudience,
                                            jwt.getAudience()
                                    ),
                            null
                    )
            );
        };
    }

    /**
     * Combines two JWT validators.
     */
    private static OAuth2TokenValidator<Jwt> allOf(
            OAuth2TokenValidator<Jwt> first,
            OAuth2TokenValidator<Jwt> second
    ) {
        return jwt -> {
            var firstResult = first.validate(jwt);
            var secondResult = second.validate(jwt);

            var failures = new ArrayList<>(
                    firstResult.getErrors()
            );

            failures.addAll(secondResult.getErrors());

            return failures.isEmpty()
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(failures);
        };
    }

    /**
     * Keycloak realm-role mapping.
     */
    @Bean
    KeycloakRealmRoleConverter keycloakRealmRoleConverter() {
        return new KeycloakRealmRoleConverter();
    }

    /** Problem+json 401 handler. */
    @Bean
    ProblemJsonAuthenticationEntryPoint
    problemJsonAuthenticationEntryPoint() {
        return new ProblemJsonAuthenticationEntryPoint();
    }

    /** Problem+json 403 handler. */
    @Bean
    ProblemJsonAccessDeniedHandler problemJsonAccessDeniedHandler() {
        return new ProblemJsonAccessDeniedHandler();
    }

    /**
     * Renders 401 problem+json for missing or invalid tokens.
     */
    static final class ProblemJsonAuthenticationEntryPoint
            implements AuthenticationEntryPoint {

        @Override
        public void commence(
                jakarta.servlet.http.HttpServletRequest request,
                jakarta.servlet.http.HttpServletResponse response,
                AuthenticationException authException
        ) {
            writeProblem(
                    response,
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.UNAUTHORIZED,
                    "Missing or invalid authentication token"
            );
        }
    }

    /**
     * Renders 403 problem+json for insufficient permissions.
     */
    static final class ProblemJsonAccessDeniedHandler
            implements AccessDeniedHandler {

        @Override
        public void handle(
                jakarta.servlet.http.HttpServletRequest request,
                jakarta.servlet.http.HttpServletResponse response,
                AccessDeniedException accessDeniedException
        ) {
            writeProblem(
                    response,
                    HttpStatus.FORBIDDEN,
                    ErrorCode.FORBIDDEN,
                    "Insufficient permissions for the requested operation"
            );
        }
    }

    private static void writeProblem(
            jakarta.servlet.http.HttpServletResponse response,
            HttpStatus status,
            ErrorCode code,
            String message
    ) {
        try {
            response.setStatus(status.value());
            response.setContentType(
                    MediaType.parseMediaType(
                            ProblemJson.MEDIA_TYPE
                    ).toString()
            );

            ProblemJson body = ProblemJson.of(
                    status,
                    code,
                    message
            );

            String json = (
                    "{\"status\":%d,\"code\":\"%s\",\"message\":\"%s\","
                            + "\"traceId\":\"%s\",\"timestamp\":\"%s\"}"
            ).formatted(
                    body.status(),
                    escape(body.code()),
                    escape(body.message()),
                    escape(body.traceId()),
                    body.timestamp()
            );

            response.getWriter().write(json);

        } catch (IOException e) {
            log.warn(
                    "Failed to write security problem+json body",
                    e
            );
        }
    }

    private static String escape(String value) {
        return value == null
                ? ""
                : value.replace("\\", "\\\\")
                .replace("\"", "\\\"");
    }
}
