package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.Booking;
import com.booking.domain.BookingStatus;
import com.booking.domain.Room;
import com.booking.domain.RoomStatistics;
import com.booking.repository.BookingRepository;
import com.booking.repository.RoomRepository;
import com.booking.repository.RoomStatisticsRepository;
import com.booking.web.error.ApiExceptions;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Room usage statistics: read from the pre-aggregated room_statistics table
 * and recalculate on demand (scheduled job or manual admin trigger).
 * <p>
 * Statistics are per room per day (UTC): the number of CONFIRMED bookings and
 * the total occupied seconds, with bookings that span midnight clipped to each
 * day.
 */
@Service
public class StatisticsService {

    private final RoomStatisticsRepository statisticsRepository;
    private final BookingRepository bookingRepository;
    private final RoomRepository roomRepository;
    private final BookingProperties properties;
    private final Clock clock;

    public StatisticsService(RoomStatisticsRepository statisticsRepository,
                             BookingRepository bookingRepository,
                             RoomRepository roomRepository,
                             BookingProperties properties,
                             Clock clock) {
        this.statisticsRepository = statisticsRepository;
        this.bookingRepository = bookingRepository;
        this.roomRepository = roomRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Returns per-day statistics for a room within [from, to] (dates in UTC).
     */
    @Transactional(readOnly = true)
    public List<RoomStatistics> get(UUID roomId, LocalDate from, LocalDate to) {
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(roomId)));
        LocalDate effectiveTo = to != null ? to : LocalDate.now(clock);
        LocalDate effectiveFrom = from != null ? from : effectiveTo.minusDays(30);
        if (effectiveFrom.isAfter(effectiveTo)) {
            throw ApiExceptions.validation("from must not be after to");
        }
        return statisticsRepository.findByRoomIdAndDayBetweenOrderByDayAsc(room.getId(), effectiveFrom, effectiveTo);
    }

    /**
     * Recalculates statistics for all rooms over the configured look-back
     * window ending today (UTC). Returns the number of recalculated rows.
     * <p>
     * Transactional entry point #1. The heavy lifting lives in the
     * non-transactional {@link #doRecalculate(UUID, LocalDate, LocalDate)}
     * helper: calling the other public {@code recalculate} overload from here
     * would be a self-invocation that bypasses the Spring proxy and silently
     * drops the inner {@code @Transactional} semantics.
     */
    @Transactional
    public int recalculate() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        LocalDate from = today.minusDays(properties.statisticsDaysBack());
        return doRecalculate(null, from, today);
    }

    /**
     * Recalculates statistics for one room (or all rooms when roomId is null)
     * over [from, to] inclusive, in UTC days.
     * <p>
     * Transactional entry point #2. Delegates to the shared private helper so
     * this method never self-invokes another {@code @Transactional} method.
     */
    @Transactional
    public int recalculate(UUID roomId, LocalDate from, LocalDate to) {
        return doRecalculate(roomId, from, to);
    }

    /**
     * Shared implementation for both public {@code recalculate} overloads.
     * Deliberately NOT annotated with {@code @Transactional}: Spring AOP
     * proxies never intercept private (or internal this-) calls, so a
     * transaction annotation here would be dead code. Each public entry point
     * opens its own transaction via the proxy before reaching this method.
     */
    private int doRecalculate(UUID roomId, LocalDate from, LocalDate to) {
        List<Room> rooms = roomId != null
                ? List.of(roomRepository.findById(roomId)
                        .orElseThrow(() -> ApiExceptions.notFound("Room %s not found".formatted(roomId))))
                : roomRepository.findAll();
        Instant now = clock.instant();
        int rows = 0;
        for (Room room : rooms) {
            List<Booking> confirmed = bookingRepository.findAll(
                    BookingRepository.matchingFilters(room.getId(), BookingStatus.CONFIRMED,
                            from.atStartOfDay(ZoneOffset.UTC).toInstant(),
                            to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant(),
                            null),
                    Pageable.unpaged()).getContent();
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                final LocalDate currentDay = day;
                Instant dayStart = currentDay.atStartOfDay(ZoneOffset.UTC).toInstant();
                Instant dayEnd = currentDay.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
                long confirmedCount = 0;
                long occupiedSeconds = 0;
                for (Booking booking : confirmed) {
                    if (!booking.getStartsAt().isBefore(dayEnd) || !booking.getEndsAt().isAfter(dayStart)) {
                        continue; // no overlap with this day
                    }
                    confirmedCount++;
                    Instant overlapStart = booking.getStartsAt().isBefore(dayStart) ? dayStart : booking.getStartsAt();
                    Instant overlapEnd = booking.getEndsAt().isAfter(dayEnd) ? dayEnd : booking.getEndsAt();
                    occupiedSeconds += Duration.between(overlapStart, overlapEnd).getSeconds();
                }
                RoomStatistics.Pk pk = new RoomStatistics.Pk(room.getId(), currentDay);
                RoomStatistics stats = statisticsRepository.findById(pk)
                        .orElseGet(() -> new RoomStatistics(room.getId(), currentDay));
                stats.update((int) confirmedCount, occupiedSeconds, now);
                statisticsRepository.save(stats);
                rows++;
            }
        }
        return rows;
    }

    /**
     * Builds an empty statistics list covering every day in [from, to] - used
     * to return zero-filled days when no data exists.
     */
    public List<RoomStatistics> zeroFilled(UUID roomId, LocalDate from, LocalDate to) {
        List<RoomStatistics> existing = statisticsRepository
                .findByRoomIdAndDayBetweenOrderByDayAsc(roomId, from, to);
        List<RoomStatistics> result = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            LocalDate d = day;
            result.add(existing.stream()
                    .filter(s -> s.getDay().equals(d))
                    .findFirst()
                    .orElseGet(() -> new RoomStatistics(roomId, d)));
        }
        return result;
    }
}
