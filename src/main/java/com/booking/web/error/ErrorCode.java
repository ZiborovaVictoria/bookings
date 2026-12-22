package com.booking.web.error;

/**
 * Stable machine-readable error codes returned in problem+json responses.
 */
public enum ErrorCode {

    VALIDATION_FAILED("VALIDATION_FAILED"),
    NOT_FOUND("NOT_FOUND"),
    BOOKING_CONFLICT("BOOKING_CONFLICT"),
    CONCURRENT_MODIFICATION("CONCURRENT_MODIFICATION"),
    RATE_LIMITED("RATE_LIMITED"),
    DEPENDENCY_UNAVAILABLE("DEPENDENCY_UNAVAILABLE"),
    UNAUTHORIZED("UNAUTHORIZED"),
    FORBIDDEN("FORBIDDEN"),
    INTERNAL_ERROR("INTERNAL_ERROR");

    private final String code;

    ErrorCode(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
