package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.Booking;
import com.booking.domain.BookingStatus;
import com.booking.domain.OutboxEvent;
import com.booking.domain.Room;
import com.booking.repository.BookingRepository;
import com.booking.repository.OutboxEventRepository;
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
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Business logic for bookings.
 * <p>
 * Rules:
 * <ul>
 *   <li>startsAt must be before endsAt;</li>
 *   <li>past bookings are prohibited;</li>
 *   <li>duration is limited (default 8 hours);</li>
 *   <li>PENDING and CONFIRMED occupy the room; CANCELLED and EXPIRED release the slot;</li>
 *   <li>confirmation after the deadline is prohibited;</li>
 *   <li>reconfirming an already CONFIRMED booking is idempotent;</li>
 *   <li>a DISABLED room cannot be booked.</li>
 * </ul>
 * All time is taken from the embedded {@link Clock} (UTC), never Instant.now().
 */
@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);

    private final BookingRepository bookingRepository;
    private final RoomRepository roomRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final BookingProperties properties;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public BookingService(BookingRepository bookingRepository,
                          RoomRepository roomRepository,
                          OutboxEventRepository outboxEventRepository,
                          BookingProperties properties,
                          Clock clock,
                          ObjectMapper objectMapper) {
        this.bookingRepository = bookingRepository;
        this.roomRepository = roomRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.properties = properties;
        this.clock = clock;
        this.objectMapper = objectMapper;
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

        Room room = roomRepository.findById(roomId)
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
        booking = bookingRepository.save(booking);

        publishOutboxEvent(booking, "BOOKING_CREATED");
        return booking;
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
    @Transactional
    public Booking confirm(UUID bookingId) {
        Booking booking = find(bookingId);
        boolean alreadyConfirmed = booking.getStatus() == BookingStatus.CONFIRMED;
        booking.confirm(clock.instant());
        Booking saved = bookingRepository.save(booking);
        if (!alreadyConfirmed) {
            publishOutboxEvent(saved, "BOOKING_CONFIRMED");
        }
        return saved;
    }

    /**
     * Cancels a booking. Idempotent for an already CANCELLED booking; EXPIRED
     * bookings cannot be cancelled.
     */
    @Transactional
    public Booking cancel(UUID bookingId) {
        Booking booking = find(bookingId);
        booking.cancel();
        Booking saved = bookingRepository.save(booking);
        publishOutboxEvent(saved, "BOOKING_CANCELLED");
        return saved;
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
            publishOutboxEvent(booking, "BOOKING_EXPIRED");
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

    private void publishOutboxEvent(Booking booking, String eventType) {
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("bookingId", booking.getId());
            payload.put("roomId", booking.getRoomId());
            payload.put("organizerId", booking.getOrganizerId());
            payload.put("status", booking.getStatus().name());
            payload.put("startsAt", booking.getStartsAt().toString());
            payload.put("endsAt", booking.getEndsAt().toString());
            String json = objectMapper.writeValueAsString(payload);
            Instant now = clock.instant();
            outboxEventRepository.save(new OutboxEvent(booking.getId().toString(), eventType, json, now));
        } catch (Exception e) {
            // Outbox write must never break the main flow; log and continue.
            // Jackson 3 throws the unchecked JacksonException, covered here too.
            log.warn("Failed to serialize outbox payload for booking {}", booking.getId(), e);
        }
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return 20;
        }
        return Math.min(size, 100);
    }
}
