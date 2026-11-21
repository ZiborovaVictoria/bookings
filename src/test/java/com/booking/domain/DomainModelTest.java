package com.booking.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for the domain model: status transitions, overlap logic and
 * entity helpers (spec section 3.2 booking rules and section 13 unit tests).
 */
class DomainModelTest {

    private static final Instant START = Instant.parse("2026-06-02T09:00:00Z");
    private static final Instant END = Instant.parse("2026-06-02T11:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-06-02T08:00:00Z");
    private static final Instant CREATED = Instant.parse("2026-06-01T10:00:00Z");

    private final Room room = new Room("Room 1", 10, "Floor 1");

    private Booking pendingBooking() {
        Booking booking = new Booking(room, "user-1", "Meeting", START, END, DEADLINE);
        booking.setTimestamps(CREATED);
        return booking;
    }

    // ------------------------------------------------------------------
    // Booking status transitions
    // ------------------------------------------------------------------

    @Test
    void confirmTransitionsPendingBookingBeforeDeadline() {
        Booking booking = pendingBooking();

        booking.confirm(DEADLINE.minusSeconds(1));

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    void confirmIsIdempotentForAlreadyConfirmedBooking() {
        Booking booking = pendingBooking();
        booking.confirm(CREATED);

        booking.confirm(DEADLINE.plusSeconds(3600)); // even after the deadline

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    void confirmAfterDeadlineIsProhibited() {
        Booking booking = pendingBooking();

        assertThatThrownBy(() -> booking.confirm(DEADLINE.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("deadline");
    }

    @Test
    void confirmOfCancelledBookingIsProhibited() {
        Booking booking = pendingBooking();
        booking.cancel();

        assertThatThrownBy(() -> booking.confirm(CREATED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CANCELLED");
    }

    @Test
    void confirmOfExpiredBookingIsProhibited() {
        Booking booking = pendingBooking();
        booking.expire();

        assertThatThrownBy(() -> booking.confirm(CREATED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EXPIRED");
    }

    @Test
    void cancelTransitionsPendingAndConfirmedBookings() {
        Booking pending = pendingBooking();
        pending.cancel();
        assertThat(pending.getStatus()).isEqualTo(BookingStatus.CANCELLED);

        Booking confirmed = pendingBooking();
        confirmed.confirm(CREATED);
        confirmed.cancel();
        assertThat(confirmed.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void cancelIsIdempotent() {
        Booking booking = pendingBooking();
        booking.cancel();

        booking.cancel();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void cancelOfExpiredBookingIsProhibited() {
        Booking booking = pendingBooking();
        booking.expire();

        assertThatThrownBy(booking::cancel)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EXPIRED");
    }

    @Test
    void expireMarksBookingExpired() {
        Booking booking = pendingBooking();

        booking.expire();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.EXPIRED);
    }

    @Test
    void occupiesRoomOnlyForPendingAndConfirmed() {
        Booking pending = pendingBooking();
        assertThat(pending.occupiesRoom()).isTrue();

        pending.confirm(CREATED);
        assertThat(pending.occupiesRoom()).isTrue();

        pending.cancel();
        assertThat(pending.occupiesRoom()).isFalse();

        Booking expired = pendingBooking();
        expired.expire();
        assertThat(expired.occupiesRoom()).isFalse();
    }

    // ------------------------------------------------------------------
    // Booking overlap logic (half-open interval [start, end))
    // ------------------------------------------------------------------

    @Test
    void overlapsDetectsIntersectingIntervals() {
        Booking booking = pendingBooking();

        assertThat(booking.overlaps(START, END)).isTrue();
        assertThat(booking.overlaps(START.minusSeconds(600), END.plusSeconds(600))).isTrue();
        assertThat(booking.overlaps(START.plusSeconds(600), END.minusSeconds(600))).isTrue();
        assertThat(booking.overlaps(START.minusSeconds(600), START.plusSeconds(600))).isTrue();
    }

    @Test
    void adjacentAndDisjointIntervalsDoNotOverlap() {
        Booking booking = pendingBooking();

        // [09:00, 11:00) vs [11:00, 12:00): touching edges are not an overlap.
        assertThat(booking.overlaps(END, END.plusSeconds(3600))).isFalse();
        // Entirely before.
        assertThat(booking.overlaps(START.minusSeconds(7200), START.minusSeconds(3600))).isFalse();
        // Entirely after.
        assertThat(booking.overlaps(END.plusSeconds(3600), END.plusSeconds(7200))).isFalse();
    }

    @Test
    void setTimestampsSetsBothCreationAndModificationTime() {
        Booking booking = pendingBooking();

        assertThat(booking.getCreatedAt()).isEqualTo(CREATED);
        assertThat(booking.getUpdatedAt()).isEqualTo(CREATED);
        assertThat(booking.getRoom()).isSameAs(room);
        assertThat(booking.getOrganizerId()).isEqualTo("user-1");
        assertThat(booking.getTitle()).isEqualTo("Meeting");
        assertThat(booking.getStartsAt()).isEqualTo(START);
        assertThat(booking.getEndsAt()).isEqualTo(END);
        assertThat(booking.getConfirmationDeadline()).isEqualTo(DEADLINE);
        assertThat(booking.getVersion()).isZero();
    }

    // ------------------------------------------------------------------
    // Room
    // ------------------------------------------------------------------

    @Test
    void newRoomIsActiveWithZeroVersion() {
        assertThat(room.getStatus()).isEqualTo(RoomStatus.ACTIVE);
        assertThat(room.isActive()).isTrue();
        assertThat(room.getVersion()).isZero();
        assertThat(room.getId()).isNull();
    }

    @Test
    void roomUpdateAppliesProvidedFieldsOnly() {
        room.update("Renamed", 20, "Floor 2");
        assertThat(room.getName()).isEqualTo("Renamed");
        assertThat(room.getCapacity()).isEqualTo(20);
        assertThat(room.getLocation()).isEqualTo("Floor 2");

        room.update(null, null, null);
        assertThat(room.getName()).isEqualTo("Renamed");
        assertThat(room.getCapacity()).isEqualTo(20);
        assertThat(room.getLocation()).isEqualTo("Floor 2");
    }

    @Test
    void roomUpdateRejectsBlankNameAndNonPositiveCapacity() {
        assertThatThrownBy(() -> room.update("   ", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("blank");

        assertThatThrownBy(() -> room.update(null, 0, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("capacity");

        assertThatThrownBy(() -> room.update(null, -3, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("capacity");
    }

    @Test
    void roomDisableIsFlagOnlyAndTouchUpdatesTimestamp() {
        Instant now = Instant.parse("2026-06-03T12:00:00Z");

        room.touch(now);
        room.disable();

        assertThat(room.getStatus()).isEqualTo(RoomStatus.DISABLED);
        assertThat(room.isActive()).isFalse();
        assertThat(room.getUpdatedAt()).isEqualTo(now);
    }

    @Test
    void roomSetTimestampsSetsBothTimestamps() {
        Room fresh = new Room("Fresh", 5, null);

        fresh.setTimestamps(CREATED);

        assertThat(fresh.getCreatedAt()).isEqualTo(CREATED);
        assertThat(fresh.getUpdatedAt()).isEqualTo(CREATED);
        assertThat(fresh.getLocation()).isNull();
    }

    // ------------------------------------------------------------------
    // RoomStatistics and composite key
    // ------------------------------------------------------------------

    @Test
    void roomStatisticsConstructorsAndGetters() {
        RoomStatistics empty = new RoomStatistics(UUID.randomUUID(), java.time.LocalDate.parse("2026-06-02"));
        assertThat(empty.getConfirmedCount()).isZero();
        assertThat(empty.getOccupiedSeconds()).isZero();
        assertThat(empty.getCalculatedAt()).isNull();

        RoomStatistics stats = new RoomStatistics(UUID.randomUUID(),
                java.time.LocalDate.parse("2026-06-02"), 3, 7200, CREATED);
        assertThat(stats.getConfirmedCount()).isEqualTo(3);
        assertThat(stats.getOccupiedSeconds()).isEqualTo(7200);
        assertThat(stats.getCalculatedAt()).isEqualTo(CREATED);

        stats.update(5, 10800, Instant.parse("2026-06-02T23:00:00Z"));
        assertThat(stats.getConfirmedCount()).isEqualTo(5);
        assertThat(stats.getOccupiedSeconds()).isEqualTo(10800);
        assertThat(stats.getCalculatedAt()).isEqualTo(Instant.parse("2026-06-02T23:00:00Z"));
    }

    @Test
    void statisticsPkEqualityAndHashCode() {
        UUID roomId = UUID.randomUUID();
        java.time.LocalDate day = java.time.LocalDate.parse("2026-06-02");

        RoomStatistics.Pk pk = new RoomStatistics.Pk(roomId, day);
        RoomStatistics.Pk same = new RoomStatistics.Pk(roomId, day);
        RoomStatistics.Pk otherRoom = new RoomStatistics.Pk(UUID.randomUUID(), day);
        RoomStatistics.Pk otherDay = new RoomStatistics.Pk(roomId, day.plusDays(1));

        assertThat(pk).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(pk).isNotEqualTo(otherRoom);
        assertThat(pk).isNotEqualTo(otherDay);
        assertThat(pk).isNotEqualTo(null);
        assertThat(pk).isNotEqualTo("not a pk");
        assertThat(new RoomStatistics.Pk()).isEqualTo(new RoomStatistics.Pk());
    }

    // ------------------------------------------------------------------
    // AuditLog
    // ------------------------------------------------------------------

    @Test
    void auditLogGetters() {
        AuditLog log = new AuditLog("user-1", "ROOM_CREATED", "ROOM",
                UUID.randomUUID().toString(), "{\"capacity\":10}", CREATED);

        assertThat(log.getActorId()).isEqualTo("user-1");
        assertThat(log.getAction()).isEqualTo("ROOM_CREATED");
        assertThat(log.getEntityType()).isEqualTo("ROOM");
        assertThat(log.getEntityId()).isNotBlank();
        assertThat(log.getMetadata()).isEqualTo("{\"capacity\":10}");
        assertThat(log.getCreatedAt()).isEqualTo(CREATED);
        assertThat(log.getId()).isNull();
    }
}
