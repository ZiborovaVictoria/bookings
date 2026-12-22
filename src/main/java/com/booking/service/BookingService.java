package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.Booking;
import com.booking.domain.BookingResult;
import com.booking.domain.BookingStatus;
import com.booking.domain.Room;
import com.booking.repository.BookingRepository;
import com.booking.repository.RoomRepository;
import com.booking.web.error.ApiExceptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Business logic for bookings.
 */
@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);

    private final BookingRepository bookingRepository;
    private final RoomRepository roomRepository;
    private final BookingProperties properties;
    private final Clock clock;

    public BookingService(BookingRepository bookingRepository,
                          RoomRepository roomRepository,
                          BookingProperties properties,
                          Clock clock) {
        this.bookingRepository = bookingRepository;
        this.roomRepository = roomRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The authenticated caller: the JWT subject plus whether the token carries
     * the ADMIN role. Passed from the web layer so the service performs the
     * ownership checks (spec section 8) without depending on Spring Security.
     */
    public record Caller(String subject, boolean admin) {
        public Caller {
            if (subject == null || subject.isBlank()) {
                throw ApiExceptions.unauthorized("Authenticated caller identity is required");
            }
        }
    }

    /**
     * Creates a PENDING booking after validating all booking rules. The
     * organizer is the JWT subject of the authenticated caller - it cannot be
     * supplied or overridden by the request body (spec section 8).
     */
    @Transactional
    public Booking create(Caller caller, UUID roomId, String title,
                          Instant startsAt, Instant endsAt) {
        Instant now = clock.instant();
        String organizerId = caller.subject();

        if (title == null || title.isBlank()) {
            throw ApiExceptions.validation("Meeting name is required");
        }
        if (startsAt == null || endsAt == null) {
            throw ApiExceptions.validation("startsAt and endsAt are required");
        }
        if (!startsAt.isBefore(endsAt)) {
            throw ApiExceptions.validation("startsAt must be before endsAt");
        }
        if (!startsAt.isAfter(now)) {
            throw ApiExceptions.validation("Past bookings are prohibited");
        }
        if (startsAt.isBefore(now.plus(properties.minLeadTime()))) {
            throw ApiExceptions.validation(
                    "Booking must start at least %s in the future".formatted(properties.minLeadTime()));
        }
        Duration duration = Duration.between(startsAt, endsAt);
        if (duration.compareTo(properties.maxDuration()) > 0) {
            throw ApiExceptions.validation(
                    "Booking duration must not exceed %s".formatted(properties.maxDuration()));
        }

        // Per-organizer rate limiting (429).
        Instant windowStart = now.minus(properties.rateLimitWindow());
        long createdInWindow = bookingRepository.countByOrganizerIdAndCreatedAtAfter(organizerId, windowStart);
        if (createdInWindow >= properties.bookingRateLimit()) {
            throw ApiExceptions.rateLimit(
                    "Rate limit exceeded: at most %d bookings per %s".formatted(
                            properties.bookingRateLimit(), properties.rateLimitWindow()));
        }

        // exactly one of two concurrent creates can succeed.
        Room room = roomRepository.lockByIdForUpdate(roomId)
                .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(roomId)));
        if (!room.isActive()) {
            throw ApiExceptions.bookingConflict(
                    "Room %s is DISABLED and cannot be booked".formatted(roomId));
        }

        List<Booking> conflicts = bookingRepository.findOverlapping(roomId, startsAt, endsAt);
        if (!conflicts.isEmpty()) {
            throw ApiExceptions.bookingConflict(
                    "Room %s is already booked for the requested interval".formatted(roomId));
        }

        Instant confirmationDeadline = startsAt.minus(properties.confirmationWindow());
        if (!confirmationDeadline.isAfter(now)) {
            confirmationDeadline = now.plus(Duration.ofMinutes(15));
        }
        Booking booking = new Booking(room, organizerId, title.trim(), startsAt, endsAt, confirmationDeadline);
        booking.setTimestamps(now);
        return bookingRepository.save(booking);
    }

    /**
     * Command-object variant of {@link #create}.
     * The command carries the configured bounds, validation is
     * identical.
     */
    @Transactional
    public Booking create(Caller caller, BookingCommand command) {
        Room room = command.room();
        Instant startsAt = command.startsAt();
        Instant endsAt = command.endsAt();
        Instant now = clock.instant();

        if (!startsAt.isBefore(endsAt)) {
            throw ApiExceptions.validation("startsAt must be before endsAt");
        }
        if (!startsAt.isAfter(now)) {
            throw ApiExceptions.validation("Past bookings are prohibited");
        }
        if (startsAt.isBefore(now.plus(command.minLeadTime()))) {
            throw ApiExceptions.validation(
                    "Booking must start at least %s in the future".formatted(command.minLeadTime()));
        }
        Duration duration = Duration.between(startsAt, endsAt);
        if (duration.compareTo(command.maxDuration()) > 0) {
            throw ApiExceptions.validation(
                    "Booking duration must not exceed %s".formatted(command.maxDuration()));
        }

        Room locked = roomRepository.lockByIdForUpdate(room.getId())
                .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(room.getId())));
        if (!locked.isActive()) {
            throw ApiExceptions.bookingConflict(
                    "Room %s is DISABLED and cannot be booked".formatted(room.getId()));
        }

        List<Booking> conflicts = bookingRepository.findOverlapping(room.getId(), startsAt, endsAt);
        if (!conflicts.isEmpty()) {
            throw ApiExceptions.bookingConflict(
                    "Room %s is already booked for the requested interval".formatted(room.getId()));
        }

        Instant confirmationDeadline = startsAt.minus(properties.confirmationWindow());
        if (!confirmationDeadline.isAfter(now)) {
            confirmationDeadline = now.plus(Duration.ofMinutes(15));
        }
        Booking booking = new Booking(locked, caller.subject(), command.title(),
                startsAt, endsAt, confirmationDeadline);
        booking.setTimestamps(now);
        return bookingRepository.save(booking);
    }

    /**
     * Returns a booking by id, visible to its organizer and to ADMIN. A USER
     * requesting a foreign booking receives the same 404 as a missing booking,
     * so foreign ids cannot be probed (spec section 8: ownership checked in
     * the application service, agreed 404).
     */
    @Transactional(readOnly = true)
    public Booking get(Caller caller, UUID bookingId) {
        Booking booking = find(bookingId);
        requireOrganizerOrAdmin(caller, booking);
        return booking;
    }

    /**
     * Search with filters. A USER can only ever see their own bookings; an
     * ADMIN may browse everyone's (organizerId filter = any organizer).
     */
    @Transactional(readOnly = true)
    public Page<Booking> search(Caller caller, UUID roomId, BookingStatus status,
                                Instant from, Instant to, String requestedOrganizerId,
                                int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), clampSize(size), Sort.by("startsAt").descending());
        if (roomId != null) {
            roomRepository.findById(roomId)
                    .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(roomId)));
        }
        // USER: the filter is clamped to the caller's own subject, so a USER
        // can only ever see their own bookings. ADMIN: the requested filter
        // (if any) is honoured.
        String effectiveOrganizer = caller.admin()
                ? (requestedOrganizerId == null || requestedOrganizerId.isBlank() ? null : requestedOrganizerId)
                : caller.subject();
        return bookingRepository.findAll(
                BookingRepository.matchingFilters(roomId, status, from, to, effectiveOrganizer), pageable);
    }

    /**
     * Confirms a booking and maps the sealed {@link BookingResult} outcome
     * with a pattern-matching switch. Only the organizer of the booking may
     * confirm it (spec section 3.2: "confirm one's own booking" - even an
     * ADMIN confirms only own bookings). Idempotent for an already CONFIRMED
     * booking; confirmation after the deadline is prohibited.
     */
    @Transactional
    public BookingResult confirm(Caller caller, UUID bookingId) {
        Booking booking = find(bookingId);
        requireOrganizer(caller, booking);
        BookingResult result = booking.confirm(clock.instant());
        // Record pattern deconstruction: the compiler guarantees that every
        // permitted BookingResult subtype is handled here.
        return switch (result) {
            case BookingResult.Confirmed(Booking b, Instant at) -> {
                log.info("Booking {} confirmed at {}", b.getId(), at);
                bookingRepository.save(b);
                yield result;
            }
            case BookingResult.AlreadyConfirmed(Booking b) -> result;
            case BookingResult.Created unused -> throw new IllegalStateException(
                    "Unexpected created outcome while confirming booking " + unused.booking().getId());
            case BookingResult.Cancelled unused -> throw new IllegalStateException(
                    "Unexpected cancelled outcome while confirming booking " + unused.booking().getId());
        };
    }

    /**
     * Cancels a booking. A USER may cancel only their own booking; an ADMIN
     * may cancel any booking (spec section 3.2/8). Idempotent for an already
     * CANCELLED booking; EXPIRED bookings cannot be cancelled.
     */
    @Transactional
    public BookingResult cancel(Caller caller, UUID bookingId) {
        Booking booking = find(bookingId);
        requireOrganizerOrAdmin(caller, booking);
        BookingResult result = booking.cancel();
        return switch (result) {
            // Record pattern with a guard: only a fresh cancellation is persisted.
            case BookingResult.Cancelled(Booking b, boolean idempotent) when !idempotent -> {
                log.info("Booking {} cancelled", b.getId());
                bookingRepository.save(b);
                yield result;
            }
            case BookingResult.Cancelled cancelled -> result;
            case BookingResult.AlreadyConfirmed unused -> throw new IllegalStateException(
                    "Unexpected confirmed outcome while cancelling booking " + unused.booking().getId());
            case BookingResult.Created unused -> throw new IllegalStateException(
                    "Unexpected created outcome while cancelling booking " + unused.booking().getId());
            case BookingResult.Confirmed unused -> throw new IllegalStateException(
                    "Unexpected confirmed outcome while cancelling booking " + unused.booking().getId());
        };
    }

    /**
     * Marks PENDING bookings whose confirmation deadline has passed as EXPIRED.
     * Called by the scheduled expiry sweep.
     */
    @Transactional
    public int expireOverdue() {
        Instant now = clock.instant();
        List<Booking> overdue = bookingRepository.findExpiredPending(now);
        for (Booking booking : overdue) {
            booking.expire();
        }
        if (!overdue.isEmpty()) {
            log.info("Expired {} overdue bookings", overdue.size());
        }
        return overdue.size();
    }

    private Booking find(UUID bookingId) {
        return bookingRepository.findById(bookingId)
                .orElseThrow(() -> ApiExceptions.notFound("Booking %s not found".formatted(bookingId)));
    }

    /**
     * Ownership check for reads/cancellation (spec section 8): rules are
     * enforced in the application service, not only by controller
     * annotations. A USER is denied with the same 404 as a missing booking so
     * foreign ids cannot be probed; an ADMIN passes for any booking.
     */
    private static void requireOrganizerOrAdmin(Caller caller, Booking booking) {
        if (caller.admin()) {
            return;
        }
        requireOrganizer(caller, booking);
    }

    /**
     * Strict organizer-only check (spec section 3.2: confirmation is
     * organizer-only, even for ADMIN).
     */
    private static void requireOrganizer(Caller caller, Booking booking) {
        if (!caller.subject().equals(booking.getOrganizerId())) {
            throw ApiExceptions.notFound("Booking %s not found".formatted(booking.getId()));
        }
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, 100);
    }
}
