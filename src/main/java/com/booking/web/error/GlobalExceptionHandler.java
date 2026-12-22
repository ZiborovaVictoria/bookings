package com.booking.web.error;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.stream.Collectors;

/**
 * Maps all errors to application/problem+json with
 * status, code, message, traceId, timestamp.
 * <p>
 * 400 validation, 404 missing resource, 409 booking conflicts,
 * 429 rate limit, 503 unavailable critical dependency.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemJson> handleApiException(ApiException ex) {
        return build(ex.status(), ex.errorCode(), ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemJson> handleValidation(MethodArgumentNotValidException ex) {
        String details = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                details.isBlank() ? "Validation failed" : details);
    }

    /**
     * Built-in method validation (Spring 6.1+): the generated API interfaces are
     * annotated with {@code @Validated} and their query parameters carry
     * {@code @Min}/{@code @Max} constraints. Violations surface as
     * {@link HandlerMethodValidationException}; without this handler they would
     * fall through to the catch-all and be reported as 500 instead of 400.
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ProblemJson> handleMethodValidation(HandlerMethodValidationException ex) {
        String details = ex.getParameterValidationResults().stream()
                .flatMap(result -> {
                    String name = result.getMethodParameter().getParameterName();
                    return result.getResolvableErrors().stream()
                            .map(error -> (name != null ? name : "parameter") + ": "
                                    + (error.getDefaultMessage() != null ? error.getDefaultMessage() : "invalid value"));
                })
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                details.isBlank() ? "Validation failed" : details);
    }

    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public ResponseEntity<ProblemJson> handleConstraintViolation(jakarta.validation.ConstraintViolationException ex) {
        String details = ex.getConstraintViolations().stream()
                .map(violation -> {
                    String path = violation.getPropertyPath().toString();
                    String name = path.contains(".") ? path.substring(path.lastIndexOf('.') + 1) : path;
                    return name + ": " + violation.getMessage();
                })
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                details.isBlank() ? "Validation failed" : details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemJson> handleUnreadable(HttpMessageNotReadableException ex) {
        return build(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "Malformed request body");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemJson> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return build(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "Invalid value for parameter '" + ex.getName() + "'");
    }

    /**
     * The X-Organizer-Id header identifies the caller; without it a booking
     * is not found rather than a validation error, mirroring the ownership
     * rule "no identity -> agreed 404" (spec section 8).
     */
    /**
     * Method security (spec section 8): @PreAuthorize denies a valid token
     * without the required role with 403. Without this handler the catch-all
     * below would turn it into 500.
     */
    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ProblemJson> handleAccessDenied(
            org.springframework.security.access.AccessDeniedException ex) {
        return build(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN,
                "Insufficient permissions for the requested operation");
    }

    /**
     * Authentication failures reaching the web layer (token rejected after
     * the filter chain, e.g. expired mid-request) surface as 401.
     */
    @ExceptionHandler(org.springframework.security.core.AuthenticationException.class)
    public ResponseEntity<ProblemJson> handleAuthentication(
            org.springframework.security.core.AuthenticationException ex) {
        return build(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED,
                "Missing or invalid authentication token");
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<ProblemJson> handleIllegalState(RuntimeException ex) {
        return build(HttpStatus.CONFLICT, ErrorCode.BOOKING_CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ProblemJson> handleOptimisticLock(ObjectOptimisticLockingFailureException ex) {
        return build(HttpStatus.CONFLICT, ErrorCode.CONCURRENT_MODIFICATION,
                "The resource was modified concurrently; retry with fresh data");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemJson> handleNoResource(NoResourceFoundException ex) {
        return build(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "Resource not found");
    }

    @ExceptionHandler(org.springframework.dao.DataAccessResourceFailureException.class)
    public ResponseEntity<ProblemJson> handleDataAccessFailure(
            org.springframework.dao.DataAccessResourceFailureException ex) {
        log.error("Critical dependency unavailable", ex);
        return build(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.DEPENDENCY_UNAVAILABLE,
                "A critical dependency is unavailable");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemJson> handleUnexpected(Exception ex) {
        log.error("Unexpected error", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR,
                "Unexpected internal error");
    }

    private ResponseEntity<ProblemJson> build(HttpStatus status, ErrorCode code, String message) {
        return ResponseEntity.status(status)
                .contentType(org.springframework.http.MediaType.parseMediaType(ProblemJson.MEDIA_TYPE))
                .body(ProblemJson.of(status, code, message));
    }
}
