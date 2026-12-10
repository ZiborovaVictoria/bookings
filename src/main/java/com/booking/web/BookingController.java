package com.booking.web;

import com.booking.api.BookingsApi;
import com.booking.api.model.BookingPage;
import com.booking.api.model.BookingResponse;
import com.booking.api.model.BookingStatus;
import com.booking.api.model.CreateBookingRequest;
import com.booking.domain.Booking;
import com.booking.domain.BookingResult;
import com.booking.service.AuditService;
import com.booking.service.BookingService;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;


import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * REST adapter for the generated {@link BookingsApi} contract.
 * <p>
 * Authentication is currently disabled: the organizer id is supplied in the
 * request body and all endpoints are open to any caller.
 */
@RestController
public class BookingController implements BookingsApi {

    private final BookingService bookingService;
    private final AuditService auditService;

    public BookingController(BookingService bookingService, AuditService auditService) {
        this.bookingService = bookingService;
        this.auditService = auditService;
    }

    @Override
    public ResponseEntity<BookingResponse> createBooking(CreateBookingRequest createBookingRequest) {
        String organizerId = createBookingRequest.getOrganizerId();
        Booking booking = bookingService.create(
                createBookingRequest.getRoomId(),
                organizerId,
                createBookingRequest.getTitle(),
                DtoMappers.toInstant(createBookingRequest.getStartsAt()),
                DtoMappers.toInstant(createBookingRequest.getEndsAt()));
        auditService.record(organizerId, "BOOKING_CREATED", "BOOKING", booking.getId(),
                Map.of("roomId", booking.getRoomId().toString()));
        return ResponseEntity.status(HttpStatus.CREATED).body(DtoMappers.toDto(booking));
    }

    @Override
    public ResponseEntity<BookingResponse> getBooking(UUID bookingId) {
        Booking booking = bookingService.get(bookingId);
        return ResponseEntity.ok(DtoMappers.toDto(booking));
    }

    @Override
    public ResponseEntity<BookingPage> searchBookings(UUID roomId, BookingStatus status,
                                                      OffsetDateTime from, OffsetDateTime to,
                                                      Integer page, Integer size) {
        Page<Booking> result = bookingService.search(
                roomId,
                status == null ? null : com.booking.domain.BookingStatus.valueOf(status.name()),
                DtoMappers.toInstant(from),
                DtoMappers.toInstant(to),
                page == null ? 0 : page,
                size == null ? 20 : size);
        return ResponseEntity.ok(DtoMappers.toBookingPage(result));
    }

    @Override
    public ResponseEntity<BookingResponse> confirmBooking(UUID bookingId) {
        BookingResult result = bookingService.confirm(bookingId);
        // Pattern matching for switch converts the sealed domain result to the
        // HTTP response + audit event
        return switch (result) {
            case BookingResult.Confirmed(Booking b, _) -> {
                auditService.record(b.getOrganizerId(), "BOOKING_CONFIRMED", "BOOKING", b.getId(), Map.of());
                yield ResponseEntity.ok(DtoMappers.toDto(b));
            }
            case BookingResult.AlreadyConfirmed(Booking b) -> ResponseEntity.ok(DtoMappers.toDto(b));
            case BookingResult.Created unused -> throw new IllegalStateException(
                    "Unexpected creation result while confirming " + unused.booking().getId());
            case BookingResult.Cancelled unused -> throw new IllegalStateException(
                    "Unexpected cancellation result while confirming " + unused.booking().getId());
        };
    }

    @Override
    public ResponseEntity<BookingResponse> cancelBooking(UUID bookingId) {
        BookingResult result = bookingService.cancel(bookingId);
        return switch (result) {
            case BookingResult.Cancelled(Booking b, boolean idempotent) -> {
                if (!idempotent) {
                    auditService.record(b.getOrganizerId(), "BOOKING_CANCELLED", "BOOKING", b.getId(), Map.of());
                }
                yield ResponseEntity.ok(DtoMappers.toDto(b));
            }
            case BookingResult.AlreadyConfirmed unused -> throw new IllegalStateException(
                    "Unexpected confirmation result while cancelling " + unused.booking().getId());
            case BookingResult.Created unused -> throw new IllegalStateException(
                    "Unexpected creation result while cancelling " + unused.booking().getId());
            case BookingResult.Confirmed unused -> throw new IllegalStateException(
                    "Unexpected confirmation result while cancelling " + unused.booking().getId());
        };
    }
}
