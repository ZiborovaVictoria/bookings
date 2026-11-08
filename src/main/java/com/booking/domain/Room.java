package com.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * A bookable meeting room.
 * <p>
 * A room has a UUID, name, capacity, floor/location, ACTIVE or DISABLED
 * status, creation/modification dates and an optimistic-locking version.
 * Deactivation (DISABLED) never deletes the room or its booking history.
 */
@Entity
@Table(name = "rooms")
public class Room {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private int capacity;

    @Column
    private String location;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RoomStatus status = RoomStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected Room() {
        // JPA
    }

    public Room(String name, int capacity, String location) {
        this.name = name;
        this.capacity = capacity;
        this.location = location;
    }

    /**
     * Sets both timestamps (creation). Called by the service with the embedded
     * {@code Clock} rather than {@code Instant.now()}.
     */
    public void setTimestamps(Instant now) {
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * Updates the modification timestamp. Called by the service with the
     * embedded {@code Clock} rather than {@code Instant.now()}.
     */
    public void touch(Instant now) {
        this.updatedAt = now;
    }

    /**
     * Applies a partial update. Null fields are left unchanged.
     * Name must be non-blank and capacity must be greater than zero when provided.
     */
    public void update(String newName, Integer newCapacity, String newLocation) {
        if (newName != null) {
            if (newName.isBlank()) {
                throw new IllegalArgumentException("Room name must not be blank");
            }
            this.name = newName;
        }
        if (newCapacity != null) {
            if (newCapacity <= 0) {
                throw new IllegalArgumentException("Room capacity must be greater than zero");
            }
            this.capacity = newCapacity;
        }
        if (newLocation != null) {
            this.location = newLocation;
        }
    }

    /**
     * Deactivates the room. Idempotent; history is preserved.
     */
    public void disable() {
        this.status = RoomStatus.DISABLED;
    }

    public boolean isActive() {
        return status == RoomStatus.ACTIVE;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public int getCapacity() {
        return capacity;
    }

    public String getLocation() {
        return location;
    }

    public RoomStatus getStatus() {
        return status;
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
