package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.Booking;
import com.booking.domain.Room;
import com.booking.domain.RoomStatistics;
import com.booking.repository.BookingRepository;
import com.booking.repository.RoomRepository;
import com.booking.repository.RoomStatisticsRepository;
import com.booking.web.error.ApiException;
import com.booking.web.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link StatisticsService}: default windows, range validation
 * and the day-overlap aggregation (midnight clipping, bookings outside the
 * window, existing-row updates).
 */
@ExtendWith(MockitoExtension.class)
class StatisticsServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final ZoneOffset UTC = ZoneOffset.UTC;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private RoomStatisticsRepository statisticsRepository;

    private StatisticsService service;

    @BeforeEach
    void setUp() {
        BookingProperties properties = new BookingProperties(
                Duration.ofHours(8), Duration.ofHours(1), Duration.ZERO,
                Duration.ofMinutes(1), 20, Duration.ofHours(1), 7);
        service = new StatisticsService(statisticsRepository, bookingRepository, roomRepository,
                properties, CLOCK);
    }

    private static Room room() {
        return new Room("Board room", 10, "Floor 1");
    }

    private static Booking confirmedBooking(Room room, Instant startsAt, Instant endsAt) {
        // Deadline NOW is not in the past relative to the fixed clock, so
        // confirm(NOW) succeeds regardless of when the booking starts.
        Booking booking = new Booking(room, "user-1", "Meeting", startsAt, endsAt, NOW);
        booking.setTimestamps(NOW);
        booking.confirm(NOW);
        return booking;
    }

    // ------------------------------------------------------------------
    // get
    // ------------------------------------------------------------------

    @Test
    void getRejectsUnknownRoom() {
        when(roomRepository.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(UUID.randomUUID(), null, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void getRejectsInvertedRange() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room()));

        assertThatThrownBy(() -> service.get(roomId, LocalDate.parse("2026-06-02"), LocalDate.parse("2026-06-01")))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void getDefaultsToLast30DaysEndingToday() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room()));
        // room.getId() is null (id is generated on persist), so the repository
        // call passes null as the room id - match with any(), verify with isNull().
        when(statisticsRepository.findByRoomIdAndDayBetweenOrderByDayAsc(any(), any(), any()))
                .thenReturn(List.of());

        service.get(roomId, null, null);

        // Fixed clock: today = 2026-06-01, from = 2026-05-02.
        verify(statisticsRepository).findByRoomIdAndDayBetweenOrderByDayAsc(
                isNull(), eq(LocalDate.parse("2026-05-02")), eq(LocalDate.parse("2026-06-01")));
    }

    @Test
    void getUsesExplicitRange() {
        UUID roomId = UUID.randomUUID();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room()));
        when(statisticsRepository.findByRoomIdAndDayBetweenOrderByDayAsc(any(), any(), any()))
                .thenReturn(List.of());

        service.get(roomId, LocalDate.parse("2026-05-20"), LocalDate.parse("2026-05-25"));

        verify(statisticsRepository).findByRoomIdAndDayBetweenOrderByDayAsc(
                isNull(), eq(LocalDate.parse("2026-05-20")), eq(LocalDate.parse("2026-05-25")));
    }

    // ------------------------------------------------------------------
    // recalculate(roomId, from, to)
    // ------------------------------------------------------------------

    @Test
    void recalculateClipsBookingsSpanningMidnightAndSkipsOutsideWindow() {
        UUID roomId = UUID.randomUUID();
        Room room = room();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));

        LocalDate from = LocalDate.parse("2026-06-01");
        LocalDate to = LocalDate.parse("2026-06-02");

        // Confirmed booking spanning midnight 06-01 23:00 -> 06-02 01:00.
        Booking spanning = confirmedBooking(room,
                from.atStartOfDay().plusHours(23).toInstant(UTC),
                to.atStartOfDay().plusHours(1).toInstant(UTC));
        // Booking entirely before the window: must be skipped.
        Booking outside = confirmedBooking(room,
                LocalDate.parse("2026-05-31").atStartOfDay().plusHours(20).toInstant(UTC),
                LocalDate.parse("2026-05-31").atStartOfDay().plusHours(21).toInstant(UTC));

        when(bookingRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(spanning, outside)));

        // Existing row for 06-01 must be updated, 06-02 creates a new row.
        // The room is not persisted, so room.getId() is null and the service
        // looks rows up with Pk(null, day) - stub with those exact keys.
        RoomStatistics existing = new RoomStatistics(roomId, from);
        when(statisticsRepository.findById(new RoomStatistics.Pk(null, from)))
                .thenReturn(Optional.of(existing));
        when(statisticsRepository.findById(new RoomStatistics.Pk(null, to)))
                .thenReturn(Optional.empty());

        service.recalculate(roomId, from, to);

        ArgumentCaptor<RoomStatistics> captor = ArgumentCaptor.forClass(RoomStatistics.class);
        verify(statisticsRepository, org.mockito.Mockito.times(2)).save(captor.capture());

        List<RoomStatistics> saved = captor.getAllValues();
        assertThat(saved).hasSize(2);

        RoomStatistics day1 = saved.get(0);
        assertThat(day1.getDay()).isEqualTo(from);
        assertThat(day1.getConfirmedCount()).isEqualTo(1);
        assertThat(day1.getOccupiedSeconds()).isEqualTo(3600); // 23:00 -> 00:00

        RoomStatistics day2 = saved.get(1);
        assertThat(day2.getDay()).isEqualTo(to);
        assertThat(day2.getConfirmedCount()).isEqualTo(1);
        assertThat(day2.getOccupiedSeconds()).isEqualTo(3600); // 00:00 -> 01:00
    }

    @Test
    void recalculateForAllRoomsUsesConfiguredWindow() {
        when(roomRepository.findAll()).thenReturn(List.of(room(), room()));
        when(bookingRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        service.recalculate();

        // statisticsDaysBack = 7 -> days 2026-05-25 .. 2026-06-01 inclusive = 8 days,
        // times 2 rooms = 16 rows (zero bookings still produce rows).
        ArgumentCaptor<RoomStatistics> captor = ArgumentCaptor.forClass(RoomStatistics.class);
        verify(statisticsRepository, org.mockito.Mockito.times(16)).save(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(RoomStatistics::getConfirmedCount)
                .containsOnly(0L);
    }

    @Test
    void recalculateRejectsInvertedRange() {
        assertThatThrownBy(() -> service.recalculate(UUID.randomUUID(),
                LocalDate.parse("2026-06-02"), LocalDate.parse("2026-06-01")))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void recalculateRejectsUnknownRoom() {
        UUID roomId = UUID.randomUUID();
        LocalDate day = LocalDate.parse("2026-06-01");
        when(roomRepository.findById(roomId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recalculate(roomId, day, day))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void recalculateDoesNotCountBookingEndingAtMidnightOnTheNextDay() {
        UUID roomId = UUID.randomUUID();
        Room room = room();
        when(roomRepository.findById(roomId)).thenReturn(Optional.of(room));
        when(bookingRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(confirmedBooking(room,
                        Instant.parse("2026-06-01T22:00:00Z"), Instant.parse("2026-06-02T00:00:00Z")))));

        int rows = service.recalculate(roomId, LocalDate.parse("2026-06-01"), LocalDate.parse("2026-06-02"));

        assertThat(rows).isEqualTo(2);
        ArgumentCaptor<RoomStatistics> captor = ArgumentCaptor.forClass(RoomStatistics.class);
        verify(statisticsRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(RoomStatistics::getConfirmedCount).containsExactly(1L, 0L);
        assertThat(captor.getAllValues()).extracting(RoomStatistics::getOccupiedSeconds).containsExactly(7200L, 0L);
    }
}
