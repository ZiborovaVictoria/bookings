package com.booking.domain;

/**
 * Lifecycle status of a room.
 * <p>
 * A DISABLED room cannot be booked; deactivation never deletes booking history.
 */
public enum RoomStatus {
    ACTIVE,
    DISABLED
}
