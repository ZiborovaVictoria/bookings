package com.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * Pre-aggregated daily usage statistics for a room, produced by the
 * statistics calculation job.
 */
@Entity
@Table(name = "room_statistics")
@IdClass(RoomStatistics.Pk.class)
public class RoomStatistics {

    /**
     * Composite key (roomId, day).
     */
    public static class Pk implements Serializable {

        private UUID roomId;
        private LocalDate day;

        public Pk() {
            // JPA
        }

        public Pk(UUID roomId, LocalDate day) {
            this.roomId = roomId;
            this.day = day;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Pk pk = (Pk) o;
            return Objects.equals(roomId, pk.roomId) && Objects.equals(day, pk.day);
        }

        @Override
        public int hashCode() {
            return Objects.hash(roomId, day);
        }
    }

    @Id
    @Column(name = "room_id", nullable = false)
    private UUID roomId;

    @Id
    @Column(name = "day", nullable = false)
    private LocalDate day;

    @Column(name = "confirmed_count", nullable = false)
    private long confirmedCount;

    @Column(name = "occupied_seconds", nullable = false)
    private long occupiedSeconds;

    @Column(name = "calculated_at", nullable = false)
    private Instant calculatedAt;

    protected RoomStatistics() {
        // JPA
    }

    public RoomStatistics(UUID roomId, LocalDate day) {
        this.roomId = roomId;
        this.day = day;
    }

    public RoomStatistics(UUID roomId, LocalDate day, long confirmedCount,
                          long occupiedSeconds, Instant calculatedAt) {
        this.roomId = roomId;
        this.day = day;
        this.confirmedCount = confirmedCount;
        this.occupiedSeconds = occupiedSeconds;
        this.calculatedAt = calculatedAt;
    }

    /**
     * Updates the aggregated values after a recalculation.
     */
    public void update(long newConfirmedCount, long newOccupiedSeconds, Instant calculatedAt) {
        this.confirmedCount = newConfirmedCount;
        this.occupiedSeconds = newOccupiedSeconds;
        this.calculatedAt = calculatedAt;
    }

    public UUID getRoomId() {
        return roomId;
    }

    public LocalDate getDay() {
        return day;
    }

    public long getConfirmedCount() {
        return confirmedCount;
    }

    public long getOccupiedSeconds() {
        return occupiedSeconds;
    }

    public Instant getCalculatedAt() {
        return calculatedAt;
    }
}
