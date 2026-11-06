package com.booking;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stage 1 compatibility smoke test.
 * Verifies that the full stack (Spring Boot 4 + MVC + JPA/Hibernate + Security
 * OAuth2 resource server + Kafka + Flyway + PostgreSQL + Springdoc + Resilience4j)
 * starts and serves the OpenAPI contract on Java 25.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Testcontainers
class BookingApplicationTests {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17-alpine");

    @LocalServerPort
    int port;

    @Autowired
    RestTestClient restTestClient;

    @Autowired
    JwtDecoder jwtDecoder;

    @Test
    void contextLoadsWithFullStack() {
        // Reaching this point means the Spring context started successfully with:
        // - DispatcherServlet (Spring MVC)
        // - Hibernate 7.x via Spring Data JPA
        // - Spring Security OAuth2 resource server (JwtDecoder bean present)
        // - spring-kafka 4.x on the classpath (compilation-verified; KafkaAutoConfiguration
        //   is excluded in the spike because no broker is available)
        // - Flyway + PostgreSQL Testcontainer via @ServiceConnection
        // - Springdoc OpenAPI + Resilience4j on the classpath
        assertThat(jwtDecoder).isNotNull();
    }

    @Test
    void flywayMigratedTheDatabase() {
        // Flyway ran against the real PostgreSQL container during startup;
        // a failed migration would have aborted context startup entirely.
        String body = restTestClient.get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        assertThat(body).contains("UP");
    }

    @Test
    void openApiDocsAreServed() {
        // Springdoc derives runtime docs from scanned controllers (none exist yet in the
        // spike, so "paths" is empty). The static contract src/main/api/openapi.yaml is
        // verified separately by OpenAPI Generator at build time (generates SpikeApi).
        String body = restTestClient.get().uri("/v3/api-docs")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        assertThat(body).contains("\"openapi\"");
        assertThat(body).contains("\"info\"");
    }

    @Test
    void swaggerUiIsAvailable() {
        restTestClient.get().uri("/swagger-ui/index.html")
                .exchange()
                .expectStatus().isOk();
    }
}
