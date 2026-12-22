package com.booking.web;

import com.booking.api.StatisticsApi;
import com.booking.api.model.RoomStatisticsEntry;
import com.booking.service.StatisticsService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * REST adapter for the generated {@link StatisticsApi} contract.
 * <p>
 * Role rules (spec sections 4 and 8): statistics are readable by ADMIN and
 * ANALYST only.
 */
@RestController
public class StatisticsController implements StatisticsApi {

    private final StatisticsService statisticsService;

    public StatisticsController(StatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

    @Override
    @PreAuthorize("hasRole('ADMIN') or hasRole('ANALYST')")
    public ResponseEntity<List<RoomStatisticsEntry>> getRoomStatistics(UUID roomId, LocalDate from, LocalDate to) {
        List<RoomStatisticsEntry> entries = statisticsService.get(roomId, from, to).stream()
                .map(DtoMappers::toDto)
                .toList();
        return ResponseEntity.ok(entries);
    }
}

