package com.booking.web.error;

import org.springframework.http.HttpStatus;

/**
 * Concrete API exceptions for each error category, plus static factory
 * methods used by the service layer.
 */
public final class ApiExceptions {

    private ApiExceptions() {
    }

    public static ValidationException validation(String message) {
        return new ValidationException(message);
    }

    public static NotFoundException notFound(String message) {
        return new NotFoundException(message);
    }

    public static BookingConflictException bookingConflict(String message) {
        return new BookingConflictException(message);
    }

    public static ConcurrentModificationException concurrentModification(String message) {
        return new ConcurrentModificationException(message);
    }

    public static RateLimitException rateLimit(String message) {
        return new RateLimitException(message);
    }

    public static DependencyUnavailableException dependencyUnavailable(String message) {
        return new DependencyUnavailableException(message);
    }

    public static UnauthorizedException unauthorized(String message) {
        return new UnauthorizedException(message);
    }

    public static ForbiddenException forbidden(String message) {
        return new ForbiddenException(message);
    }

    public static final class ValidationException extends ApiException {
        public ValidationException(String message) {
            super(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message);
        }
    }

    public static final class NotFoundException extends ApiException {
        public NotFoundException(String message) {
            super(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, message);
        }
    }

    public static final class BookingConflictException extends ApiException {
        public BookingConflictException(String message) {
            super(HttpStatus.CONFLICT, ErrorCode.BOOKING_CONFLICT, message);
        }
    }

    public static final class ConcurrentModificationException extends ApiException {
        public ConcurrentModificationException(String message) {
            super(HttpStatus.CONFLICT, ErrorCode.CONCURRENT_MODIFICATION, message);
        }
    }

    public static final class RateLimitException extends ApiException {
        public RateLimitException(String message) {
            super(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.RATE_LIMITED, message);
        }
    }

    public static final class DependencyUnavailableException extends ApiException {
        public DependencyUnavailableException(String message) {
            super(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.DEPENDENCY_UNAVAILABLE, message);
        }
    }

    public static final class UnauthorizedException extends ApiException {
        public UnauthorizedException(String message) {
            super(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, message);
        }
    }

    public static final class ForbiddenException extends ApiException {
        public ForbiddenException(String message) {
            super(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, message);
        }
    }
}
