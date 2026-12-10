package com.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * A meeting room booking.
 * <p>
 * A booking has a UUID, roomId, organizerId, meeting name, startsAt, endsAt,
 * status, confirmationDeadline, createdAt, updatedAt and an optimistic version.
 * All instants are stored in UTC.
 */
@Entity
@Table(name = "bookings")
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "room_id", nullable = false)
    private Room room;

    @Column(name = "organizer_id", nullable = false)
    private String organizerId;

    @Column(nullable = false)
    private String title;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private BookingStatus status = BookingStatus.PENDING;

    @Column(name = "confirmation_deadline", nullable = false)
    private Instant confirmationDeadline;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected Booking() {
        // JPA
    }

    /**
     * Sets creation/modification timestamps from the embedded Clock.
     * Called by the service layer - business logic never uses Instant.now().
     */
    public void setTimestamps(Instant now) {
        this.createdAt = now;
        this.updatedAt = now;
    }

    public Booking(Room room, String organizerId, String title, Instant startsAt,
                   Instant endsAt, Instant confirmationDeadline) {
        this.room = room;
        this.organizerId = organizerId;
        this.title = title;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.confirmationDeadline = confirmationDeadline;
    }

    /**
     * Confirms the booking and reports the outcome as part of the sealed
     * {@link BookingResult} model (section 12).
     * <p>
     * Idempotent: confirming an already CONFIRMED booking yields
     * {@link BookingResult.AlreadyConfirmed}. Confirmation after the deadline
     * is prohibited.
     */
    public BookingResult confirm(Instant now) {
        if (status == BookingStatus.CONFIRMED) {
            return new BookingResult.AlreadyConfirmed(this); // idempotent re-confirmation
        }
        if (status != BookingStatus.PENDING) {
            throw new IllegalStateException(
                    "Booking in status " + status + " cannot be confirmed");
        }
        if (now.isAfter(confirmationDeadline)) {
            throw new IllegalStateException(
                    "Confirmation deadline " + confirmationDeadline + " has passed");
        }
        this.status = BookingStatus.CONFIRMED;
        return new BookingResult.Confirmed(this, now);
    }

    /**
     * Cancels the booking. Only meaningful from PENDING or CONFIRMED.
     * Cancelling releases the room slot.
     */
    public BookingResult cancel() {
        if (status == BookingStatus.CANCELLED) {
            return new BookingResult.Cancelled(this, true); // idempotent
        }
        if (status != BookingStatus.PENDING && status != BookingStatus.CONFIRMED) {
            throw new IllegalStateException(
                    "Booking in status " + status + " cannot be cancelled");
        }
        this.status = BookingStatus.CANCELLED;
        return new BookingResult.Cancelled(this, false);
    }

    /**
     * Marks the booking as expired (deadline passed without confirmation).
     */
    public void expire() {
        this.status = BookingStatus.EXPIRED;
    }

    /**
     * Whether this booking currently occupies the room slot.
     */
    public boolean occupiesRoom() {
        return status == BookingStatus.PENDING || status == BookingStatus.CONFIRMED;
    }

    /**
     * Whether this booking overlaps the half-open interval [start, end).
     */
    public boolean overlaps(Instant start, Instant end) {
        return startsAt.isBefore(end) && endsAt.isAfter(start);
    }

    public UUID getId() {
        return id;
    }

    public Room getRoom() {
        return room;
    }

    public UUID getRoomId() {
        return room.getId();
    }

    public String getOrganizerId() {
        return organizerId;
    }

    public String getTitle() {
        return title;
    }

    public Instant getStartsAt() {
        return startsAt;
    }

    public Instant getEndsAt() {
        return endsAt;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public Instant getConfirmationDeadline() {
        return confirmationDeadline;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
