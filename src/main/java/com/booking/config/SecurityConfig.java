package com.booking.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Authentication is currently disabled: every request is permitted.
 * <p>
 * A SecurityFilterChain bean is still declared because the Spring Security
 * starter remains on the classpath; without it, Boot's default
 * {@code @ConditionalOnDefaultWebSecurity} chain would require authentication
 * on all endpoints. To re-enable authentication later, restore the OAuth2
 * resource server configuration here (JWT decoder, method security and
 * role-based authorization) and the {@code securitySchemes} section in
 * src/main/resources/openapi/booking-api.yaml.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain bookingSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }
}
