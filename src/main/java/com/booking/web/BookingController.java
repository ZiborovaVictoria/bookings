package com.booking.web;

import com.booking.api.BookingsApi;
import com.booking.api.model.BookingPage;
import com.booking.api.model.BookingResponse;
import com.booking.api.model.BookingStatus;
import com.booking.api.model.CreateBookingRequest;
import com.booking.domain.Booking;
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
        Booking booking = bookingService.confirm(bookingId);
        auditService.record(booking.getOrganizerId(), "BOOKING_CONFIRMED", "BOOKING", booking.getId(), Map.of());
        return ResponseEntity.ok(DtoMappers.toDto(booking));
    }

    @Override
    public ResponseEntity<BookingResponse> cancelBooking(UUID bookingId) {
        Booking booking = bookingService.cancel(bookingId);
        auditService.record(booking.getOrganizerId(), "BOOKING_CANCELLED", "BOOKING", booking.getId(), Map.of());
        return ResponseEntity.ok(DtoMappers.toDto(booking));
    }
}
