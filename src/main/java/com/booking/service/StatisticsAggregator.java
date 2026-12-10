package com.booking.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.LongAdder;

/**
 * CPU-bound statistics aggregation (section 12).
 * <p>
 * Work is fanned out to the bounded platform pool ({@code statisticsExecutor}
 * bean) via {@link CompletableFuture}. Per-room counters use
 * {@link ConcurrentHashMap} + {@link LongAdder} instead of a synchronized map
 * or {@code AtomicLong}: under parallel writers across pool threads a
 * LongAdder keeps per-cell sums and only collapses on read, avoiding CAS
 * contention on a single variable.
 */
public class StatisticsAggregator {

    private final ExecutorService executor;

    public StatisticsAggregator(ExecutorService executor) {
        this.executor = executor;
    }

    /**
     * Aggregation report: confirmed bookings and occupied seconds per room.
     */
    public record RoomTotals(long confirmedBookings, long occupiedSeconds) {
    }

    /**
     * Simplified per-room booking facts used by the aggregator.
     */
    public record BookingSummary(UUID roomId, Instant startsAt, Instant endsAt) {
    }

    /**
     * Sums booking counts and occupied seconds per room in parallel.
     * {@link CompletableFuture#allOf} propagates the first task failure on
     * join().
     */
    public Map<UUID, RoomTotals> aggregatePerRoom(List<BookingSummary> bookings) {
        Map<UUID, LongAdder> confirmed = new ConcurrentHashMap<>();
        Map<UUID, LongAdder> occupied = new ConcurrentHashMap<>();

        List<CompletableFuture<Void>> futures = bookings.stream()
                .map(booking -> CompletableFuture.runAsync(() -> {
                    confirmed.computeIfAbsent(booking.roomId(), id -> new LongAdder()).increment();
                    occupied.computeIfAbsent(booking.roomId(), id -> new LongAdder())
                            .add(Duration.between(booking.startsAt(), booking.endsAt()).getSeconds());
                }, executor))
                .toList();

        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

        Map<UUID, RoomTotals> totals = new ConcurrentHashMap<>();
        confirmed.forEach((roomId, counter) -> totals.put(roomId,
                new RoomTotals(counter.sum(), occupied.get(roomId).sum())));
        return totals;
    }
}
