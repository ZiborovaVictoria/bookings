package com.booking.repository;

import com.booking.domain.Room;
import com.booking.domain.RoomStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for {@link Room} aggregates.
 */
public interface RoomRepository extends JpaRepository<Room, UUID>,
        JpaSpecificationExecutor<Room> {

    /**
     * Specification for the room list filters (name, status, location).
     * <p>
     * Typed Criteria predicates are used instead of the JPQL
     * "(:param IS NULL OR ...)" pattern, which PostgreSQL cannot bind when the
     * parameter is null ("could not determine data type of parameter").
     */
    static Specification<Room> matchingFilters(String name, RoomStatus status, String location) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (name != null && !name.isBlank()) {
                predicates.add(cb.like(cb.lower(root.<String>get("name")),
                        "%" + name.toLowerCase() + "%"));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (location != null && !location.isBlank()) {
                predicates.add(cb.like(cb.lower(root.<String>get("location")),
                        "%" + location.toLowerCase() + "%"));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /**
     * ACTIVE rooms with capacity >= :capacity that have no PENDING/CONFIRMED
     * booking overlapping the half-open interval [startsAt, endsAt).
     */
    @Query("""
            SELECT r FROM Room r
            WHERE r.status = com.booking.domain.RoomStatus.ACTIVE
              AND r.capacity >= :capacity
              AND NOT EXISTS (
                  SELECT b FROM Booking b
                  WHERE b.room = r
                    AND b.status IN (com.booking.domain.BookingStatus.PENDING,
                                     com.booking.domain.BookingStatus.CONFIRMED)
                    AND b.startsAt < :endsAt
                    AND b.endsAt > :startsAt
              )
            ORDER BY r.name
            """)
    List<Room> findAvailable(@Param("startsAt") Instant startsAt,
                             @Param("endsAt") Instant endsAt,
                             @Param("capacity") int capacity);

    /**
     * Loads a room with a pessimistic write lock (SELECT ... FOR UPDATE on the
     * room row). Booking creation takes this lock first and runs the overlap
     * check inside the same transaction, so two concurrent booking attempts
     * for the same room are serialized: the second one blocks until the first
     * commits, then sees the committed booking and fails with 409 Conflict.
     * This replaces the prohibited SELECT-then-INSERT scheme, where two
     * concurrent queries could both see a free slot.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Room r WHERE r.id = :roomId")
    Optional<Room> lockByIdForUpdate(@Param("roomId") UUID roomId);
}
