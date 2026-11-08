package com.booking.web.error;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * problem+json body: status, code, message, traceId, timestamp.
 * Serialized by both the GlobalExceptionHandler and the security entry point.
 */
public record ProblemJson(
        int status,
        String code,
        String message,
        String traceId,
        OffsetDateTime timestamp) {

    public static final String MEDIA_TYPE = "application/problem+json";

    public static ProblemJson of(HttpStatus status, ErrorCode code, String message) {
        return new ProblemJson(
                status.value(),
                code.code(),
                message,
                UUID.randomUUID().toString(),
                OffsetDateTime.now());
    }

    @JsonProperty("status")
    public int status() {
        return status;
    }
}
