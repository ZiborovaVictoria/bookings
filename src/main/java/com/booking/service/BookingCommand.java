package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.Room;

import java.time.Duration;
import java.time.Instant;

/**
 * Command record for booking creation (section 12: records for command DTOs).
 * Immutable input carrier; the service reads configured bounds from it so new
 * rules need no signature change. Validation of organizer/title lives in the
 * compact constructor, so an invalid command can never exist.
 *
 * @param room        target room
 * @param organizerId non-blank organizer identifier
 * @param title       non-blank meeting name
 * @param startsAt    interval start (before endsAt)
 * @param endsAt      interval end (after startsAt)
 * @param maxDuration configured maximum booking duration
 * @param minLeadTime configured minimum lead time before a booking may start
 */
public record BookingCommand(Room room, String organizerId, String title,
                             Instant startsAt, Instant endsAt,
                             Duration maxDuration, Duration minLeadTime) {

    public BookingCommand {
        if (organizerId == null || organizerId.isBlank()) {
            throw new IllegalArgumentException("organizerId is required");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("title is required");
        }
        title = title.trim();
    }

    /**
     * Builds the command from the web-layer request using the configured
     * booking rules.
     */
    public static BookingCommand of(Room room, String organizerId, String title,
                                    Instant startsAt, Instant endsAt,
                                    BookingProperties properties) {
        return new BookingCommand(room, organizerId, title, startsAt, endsAt,
                properties.maxDuration(), properties.minLeadTime());
    }
}
