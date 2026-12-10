package com.booking.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ExecutorService + CompletableFuture + ConcurrentHashMap/LongAdder
 * where justified. Asserts correctness of the parallel aggregation and
 * functional equivalence between the virtual-thread pool (I/O-bound use) and
 * the bounded platform pool (CPU-bound statistics use) so switching executors
 * is safe. Timing comparisons belong to the JFR profiling run.
 */
class StatisticsAggregatorTest {

    private ExecutorService ioExecutor;
    private ExecutorService cpuExecutor;
    private StatisticsAggregator aggregator;

    @BeforeEach
    void setUp() {
        ioExecutor = Executors.newVirtualThreadPerTaskExecutor();
        cpuExecutor = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 1));
        aggregator = new StatisticsAggregator(cpuExecutor);
    }

    @AfterEach
    void tearDown() {
        ioExecutor.close();
        cpuExecutor.close();
    }

    private static StatisticsAggregator.BookingSummary booking(UUID roomId, long seconds) {
        Instant start = Instant.parse("2026-06-01T09:00:00Z");
        return new StatisticsAggregator.BookingSummary(roomId, start, start.plusSeconds(seconds));
    }

    @Test
    void aggregatesPerRoomWithCompletableFutureAndLongAdder() {
        UUID roomA = UUID.randomUUID();
        UUID roomB = UUID.randomUUID();
        List<StatisticsAggregator.BookingSummary> bookings = List.of(
                booking(roomA, 3600), booking(roomA, 1800), booking(roomB, 600));

        Map<UUID, StatisticsAggregator.RoomTotals> totals = aggregator.aggregatePerRoom(bookings);

        assertThat(totals).containsOnlyKeys(roomA, roomB);
        assertThat(totals.get(roomA).confirmedBookings()).isEqualTo(2);
        assertThat(totals.get(roomA).occupiedSeconds()).isEqualTo(5400);
        assertThat(totals.get(roomB).confirmedBookings()).isEqualTo(1);
        assertThat(totals.get(roomB).occupiedSeconds()).isEqualTo(600);
    }

    @Test
    void emptyInputProducesEmptyReport() {
        assertThat(aggregator.aggregatePerRoom(List.of())).isEmpty();
    }

    @Test
    void virtualThreadsAndPlatformPoolComputeTheSameTotals() {
        UUID roomId = UUID.randomUUID();
        List<StatisticsAggregator.BookingSummary> bookings = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            bookings.add(booking(roomId, ThreadLocalRandom.current().nextLong(60, 7200)));
        }

        Map<UUID, StatisticsAggregator.RoomTotals> viaVirtual =
                new StatisticsAggregator(ioExecutor).aggregatePerRoom(bookings);
        Map<UUID, StatisticsAggregator.RoomTotals> viaPlatform =
                new StatisticsAggregator(cpuExecutor).aggregatePerRoom(bookings);

        assertThat(viaVirtual.get(roomId).confirmedBookings())
                .isEqualTo(viaPlatform.get(roomId).confirmedBookings())
                .isEqualTo(500);
        assertThat(viaVirtual.get(roomId).occupiedSeconds())
                .isEqualTo(viaPlatform.get(roomId).occupiedSeconds());
    }
}
