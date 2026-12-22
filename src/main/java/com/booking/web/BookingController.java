package com.booking.web;

import com.booking.api.BookingsApi;
import com.booking.api.model.BookingPage;
import com.booking.api.model.BookingResponse;
import com.booking.api.model.BookingStatus;
import com.booking.api.model.CreateBookingRequest;
import com.booking.domain.Booking;
import com.booking.domain.BookingResult;
import com.booking.service.BookingService;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * REST adapter for the generated {@link BookingsApi} contract.
 * <p>
 * The caller is the authenticated JWT subject (spec section 8); the organizer
 * of a new booking is always the subject of the token. The service layer
 * enforces the ownership rules - a USER only reads/confirm/cancels own
 * bookings, an ADMIN may read and cancel any booking.
 */
@RestController
public class BookingController implements BookingsApi {

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @Override
    @PreAuthorize("hasRole('USER') or hasRole('ADMIN')")
    public ResponseEntity<BookingResponse> createBooking(CreateBookingRequest createBookingRequest) {
        Booking booking = bookingService.create(
                caller(),
                createBookingRequest.getRoomId(),
                createBookingRequest.getTitle(),
                DtoMappers.toInstant(createBookingRequest.getStartsAt()),
                DtoMappers.toInstant(createBookingRequest.getEndsAt()));
        return ResponseEntity.status(HttpStatus.CREATED).body(DtoMappers.toDto(booking));
    }

    @Override
    public ResponseEntity<BookingResponse> getBooking(UUID bookingId) {
        Booking booking = bookingService.get(caller(), bookingId);
        return ResponseEntity.ok(DtoMappers.toDto(booking));
    }

    @Override
    public ResponseEntity<BookingPage> searchBookings(UUID roomId, BookingStatus status,
                                                      OffsetDateTime from, OffsetDateTime to,
                                                      String organizerId,
                                                      Integer page, Integer size) {
        Page<Booking> result = bookingService.search(
                caller(),
                roomId,
                status == null ? null : com.booking.domain.BookingStatus.valueOf(status.name()),
                DtoMappers.toInstant(from),
                DtoMappers.toInstant(to),
                organizerId,
                page == null ? 0 : page,
                size == null ? 20 : size);
        return ResponseEntity.ok(DtoMappers.toBookingPage(result));
    }

    @Override
    public ResponseEntity<BookingResponse> confirmBooking(UUID bookingId) {
        BookingResult result = bookingService.confirm(caller(), bookingId);
        // Pattern matching for switch converts the sealed domain result to the
        // HTTP response
        return switch (result) {
            case BookingResult.Confirmed(Booking b, _) -> ResponseEntity.ok(DtoMappers.toDto(b));
            case BookingResult.AlreadyConfirmed(Booking b) -> ResponseEntity.ok(DtoMappers.toDto(b));
            case BookingResult.Created unused -> throw new IllegalStateException(
                    "Unexpected creation result while confirming " + unused.booking().getId());
            case BookingResult.Cancelled unused -> throw new IllegalStateException(
                    "Unexpected cancellation result while confirming " + unused.booking().getId());
        };
    }

    @Override
    public ResponseEntity<BookingResponse> cancelBooking(UUID bookingId) {
        BookingResult result = bookingService.cancel(caller(), bookingId);
        return switch (result) {
            case BookingResult.Cancelled(Booking b, _) -> ResponseEntity.ok(DtoMappers.toDto(b));
            case BookingResult.AlreadyConfirmed unused -> throw new IllegalStateException(
                    "Unexpected confirmation result while cancelling " + unused.booking().getId());
            case BookingResult.Created unused -> throw new IllegalStateException(
                    "Unexpected creation result while cancelling " + unused.booking().getId());
            case BookingResult.Confirmed unused -> throw new IllegalStateException(
                    "Unexpected confirmation result while cancelling " + unused.booking().getId());
        };
    }

    /**
     * Maps the authenticated JWT to the service-layer caller: subject plus
     * the ADMIN flag from the mapped ROLE_* authorities. Read from
     * {@link SecurityContextHolder} because the generated interface methods
     * carry only the contract parameters.
     */
    private static BookingService.Caller caller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        return new BookingService.Caller(authentication.getName(), admin);
    }
}
