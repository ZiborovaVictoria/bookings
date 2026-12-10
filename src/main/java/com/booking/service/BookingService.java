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
     * Creates a PENDING booking after validating all booking rules.
     */
    @Transactional
    public Booking create(UUID roomId, String organizerId, String title,
                          Instant startsAt, Instant endsAt) {
        Instant now = clock.instant();

        if (organizerId == null || organizerId.isBlank()) {
            throw ApiExceptions.validation("organizerId is required");
        }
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
    public Booking create(BookingCommand command) {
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
        Booking booking = new Booking(locked, command.organizerId(), command.title(),
                startsAt, endsAt, confirmationDeadline);
        booking.setTimestamps(now);
        return bookingRepository.save(booking);
    }

    /**
     * Returns a booking by id. Authentication is currently disabled, so no
     * access rights are enforced.
     */
    @Transactional(readOnly = true)
    public Booking get(UUID bookingId) {
        return find(bookingId);
    }

    /**
     * Search with filters. Authentication is currently disabled, so all
     * bookings are visible to any caller.
     */
    @Transactional(readOnly = true)
    public Page<Booking> search(UUID roomId, BookingStatus status, Instant from, Instant to,
                                int page, int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), clampSize(size), Sort.by("startsAt").descending());
        if (roomId != null) {
            roomRepository.findById(roomId)
                    .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(roomId)));
        }
        return bookingRepository.findAll(
                BookingRepository.matchingFilters(roomId, status, from, to, null), pageable);
    }

    /**
     * Confirms a booking. Idempotent for an already CONFIRMED booking;
     * confirmation after the deadline is prohibited.
     */
    /**
     * Confirms a booking and maps the sealed {@link BookingResult} outcome
     * with a pattern-matching switch. Idempotent for an already
     * CONFIRMED booking; confirmation after the deadline is prohibited.
     */
    @Transactional
    public BookingResult confirm(UUID bookingId) {
        Booking booking = find(bookingId);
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
     * Cancels a booking. Idempotent for an already CANCELLED booking; EXPIRED
     * bookings cannot be cancelled.
     */
    @Transactional
    public BookingResult cancel(UUID bookingId) {
        Booking booking = find(bookingId);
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

    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, 100);
    }
}
