package com.booking.domain;

import java.time.Instant;

/**
 * Restricted result model for booking mutations. Every mutation of {@link Booking} returns one
 * of exactly four outcomes; the compiler enforces exhaustiveness in
 * {@code switch} consumers, so adding a new outcome breaks compilation of every
 * handler until it is mapped.
 * <p>
 * The permitted subtypes are records: immutable, transparent carriers that
 * support record pattern deconstruction, e.g.
 * {@code case Confirmed(Booking b, Instant at) -> ...}.
 */
public sealed interface BookingResult {

    /**
     * A PENDING booking was created and persisted at instant {@code at}.
     */
    record Created(Booking booking, Instant at) implements BookingResult {
    }

    /**
     * The booking transitioned to CONFIRMED at instant {@code at}.
     */
    record Confirmed(Booking booking, Instant at) implements BookingResult {
    }

    /**
     * No state change: the booking was already CONFIRMED when a confirm was
     * requested (idempotent re-confirmation).
     */
    record AlreadyConfirmed(Booking booking) implements BookingResult {
    }

    /**
     * The booking is CANCELLED. {@code idempotent} is {@code true} when the
     * booking was already cancelled before this call.
     */
    record Cancelled(Booking booking, boolean idempotent) implements BookingResult {
    }
}
