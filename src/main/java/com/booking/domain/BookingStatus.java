package com.booking.domain;

/**
 * Lifecycle status of a booking.
 * <p>
 * PENDING and CONFIRMED occupy the room slot; CANCELLED and EXPIRED release it.
 */
public enum BookingStatus {
    PENDING,
    CONFIRMED,
    CANCELLED,
    EXPIRED
}
