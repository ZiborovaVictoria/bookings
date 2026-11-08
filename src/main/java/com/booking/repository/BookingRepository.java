package com.booking.repository;

import com.booking.domain.Booking;
import com.booking.domain.BookingStatus;
import com.booking.domain.Room;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Repository for {@link Booking} aggregates.
 */
public interface BookingRepository extends JpaRepository<Booking, UUID>,
        JpaSpecificationExecutor<Booking> {

    /**
     * PENDING/CONFIRMED bookings of a room overlapping the half-open interval
     * [startsAt, endsAt) - used for conflict detection and availability search.
     */
    @Query("""
            SELECT b FROM Booking b
            WHERE b.room.id = :roomId
              AND b.status IN (com.booking.domain.BookingStatus.PENDING, com.booking.domain.BookingStatus.CONFIRMED)
              AND b.startsAt < :endsAt
              AND b.endsAt > :startsAt
            """)
    List<Booking> findOverlapping(@Param("roomId") UUID roomId,
                                  @Param("startsAt") Instant startsAt,
                                  @Param("endsAt") Instant endsAt);

    /**
     * PENDING bookings whose confirmation deadline has passed - used by the
     * expiry sweep.
     */
    @Query("""
            SELECT b FROM Booking b
            WHERE b.status = com.booking.domain.BookingStatus.PENDING
              AND b.confirmationDeadline < :now
            """)
    List<Booking> findExpiredPending(@Param("now") Instant now);

    /**
     * Specification for the booking search filters (roomId, status, from, to
     * and an optional organizer restriction).
     * <p>
     * Typed Criteria predicates are used instead of the JPQL
     * "(:param IS NULL OR ...)" pattern, which PostgreSQL cannot bind when the
     * parameter is null ("could not determine data type of parameter").
     */
    static Specification<Booking> matchingFilters(UUID roomId, BookingStatus status,
                                                  Instant from, Instant to,
                                                  String organizerId) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (roomId != null) {
                predicates.add(cb.equal(root.<Room>get("room").get("id"), roomId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("startsAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("startsAt"), to));
            }
            if (organizerId != null && !organizerId.isBlank()) {
                predicates.add(cb.equal(root.get("organizerId"), organizerId));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /**
     * Number of bookings created by an organizer after the given instant -
     * used for per-organizer rate limiting (429).
     */
    long countByOrganizerIdAndCreatedAtAfter(String organizerId, Instant after);
}
