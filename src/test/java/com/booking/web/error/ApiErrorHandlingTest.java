package com.booking.web.error;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.core.MethodParameter;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the error contract: every {@link GlobalExceptionHandler}
 * branch and every {@link ApiExceptions} factory must produce the documented
 * problem+json shape (spec section 13: problem+json contract).
 */
class ApiErrorHandlingTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private MethodParameter methodParameter() throws NoSuchMethodException {
        return new MethodParameter(getClass().getDeclaredMethod("sampleMethod", String.class), 0);
    }

    @SuppressWarnings("unused")
    private void sampleMethod(String value) {
    }

    private void assertProblem(ResponseEntity<ProblemJson> response, HttpStatus status, ErrorCode code) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        MediaType contentType = response.getHeaders().getContentType();
        assertThat(contentType).isNotNull();
        assertThat(contentType.isCompatibleWith(MediaType.parseMediaType(ProblemJson.MEDIA_TYPE))).isTrue();
        ProblemJson body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.status()).isEqualTo(status.value());
        assertThat(body.code()).isEqualTo(code.code());
        assertThat(body.message()).isNotBlank();
        assertThat(body.traceId()).isNotBlank();
        assertThat(body.timestamp()).isNotNull();
    }

    // ------------------------------------------------------------------
    // ApiExceptions factories
    // ------------------------------------------------------------------

    @Test
    void exceptionFactoriesCarryStatusAndCode() {
        assertThat(ApiExceptions.validation("bad input").status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(ApiExceptions.validation("bad input").errorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);

        assertThat(ApiExceptions.notFound("missing").status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(ApiExceptions.notFound("missing").errorCode()).isEqualTo(ErrorCode.NOT_FOUND);

        assertThat(ApiExceptions.bookingConflict("overlap").status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ApiExceptions.bookingConflict("overlap").errorCode()).isEqualTo(ErrorCode.BOOKING_CONFLICT);

        assertThat(ApiExceptions.concurrentModification("stale").status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ApiExceptions.concurrentModification("stale").errorCode())
                .isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);

        assertThat(ApiExceptions.rateLimit("slow down").status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(ApiExceptions.rateLimit("slow down").errorCode()).isEqualTo(ErrorCode.RATE_LIMITED);

        assertThat(ApiExceptions.dependencyUnavailable("db down").status())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ApiExceptions.dependencyUnavailable("db down").errorCode())
                .isEqualTo(ErrorCode.DEPENDENCY_UNAVAILABLE);
    }

    // ------------------------------------------------------------------
    // GlobalExceptionHandler branches
    // ------------------------------------------------------------------

    @Test
    void apiExceptionIsMappedToItsOwnStatusAndCode() {
        assertProblem(handler.handleApiException(ApiExceptions.notFound("no such room")),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
    }

    @Test
    void validationExceptionIsMappedTo400() throws NoSuchMethodException {
        BeanPropertyBindingResult bindingResult =
                new BeanPropertyBindingResult(new Object(), "createRoomRequest");
        bindingResult.addError(new FieldError("createRoomRequest", "name", "must not be blank"));
        MethodArgumentNotValidException ex =
                new MethodArgumentNotValidException(methodParameter(), bindingResult);

        assertProblem(handler.handleValidation(ex), HttpStatus.BAD_REQUEST,
                ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void unreadableBodyIsMappedTo400() {
        HttpMessageNotReadableException ex =
                new HttpMessageNotReadableException("Malformed request body",
                        new MockHttpInputMessage(new byte[0]));

        assertProblem(handler.handleUnreadable(ex), HttpStatus.BAD_REQUEST,
                ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void typeMismatchIsMappedTo400() throws NoSuchMethodException {
        MethodArgumentTypeMismatchException ex = new MethodArgumentTypeMismatchException(
                "not-a-uuid", UUID.class, "roomId", methodParameter(), new IllegalArgumentException("x"));

        assertProblem(handler.handleTypeMismatch(ex), HttpStatus.BAD_REQUEST,
                ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void illegalStateAndIllegalArgumentAreMappedTo409() {
        assertProblem(handler.handleIllegalState(new IllegalStateException("cancelled")),
                HttpStatus.CONFLICT, ErrorCode.BOOKING_CONFLICT);
        assertProblem(handler.handleIllegalState(new IllegalArgumentException("bad")),
                HttpStatus.CONFLICT, ErrorCode.BOOKING_CONFLICT);
    }

    @Test
    void optimisticLockFailureIsMappedTo409() {
        ObjectOptimisticLockingFailureException ex =
                new ObjectOptimisticLockingFailureException(com.booking.domain.Room.class, UUID.randomUUID());

        assertProblem(handler.handleOptimisticLock(ex), HttpStatus.CONFLICT,
                ErrorCode.CONCURRENT_MODIFICATION);
    }

    @Test
    void unknownPathIsMappedTo404() {
        NoResourceFoundException ex = new NoResourceFoundException(HttpMethod.GET, "/api/v1/unknown", "unknown");

        assertProblem(handler.handleNoResource(ex), HttpStatus.NOT_FOUND,
                ErrorCode.NOT_FOUND);
    }

    @Test
    void dataAccessFailureIsMappedTo503() {
        assertProblem(handler.handleDataAccessFailure(new DataAccessResourceFailureException("db down")),
                HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.DEPENDENCY_UNAVAILABLE);
    }

    @Test
    void unexpectedExceptionIsMappedTo500() {
        assertProblem(handler.handleUnexpected(new RuntimeException("boom")),
                HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR);
    }
}
