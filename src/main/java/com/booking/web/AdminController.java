package com.booking.web;

import com.booking.api.AdminApi;
import com.booking.api.model.JobRunResponse;
import com.booking.service.StatisticsService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST adapter for the generated {@link AdminApi} contract.
 * <p>
 * Role rules (spec sections 4 and 8): manual administrative jobs are
 * ADMIN-only.
 */
@RestController
public class AdminController implements AdminApi {

    private final StatisticsService statisticsService;

    public AdminController(StatisticsService statisticsService) {
        this.statisticsService = statisticsService;
    }

    @Override
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<JobRunResponse> runStatisticsJob() {
        int rows = statisticsService.recalculate();
        return ResponseEntity.accepted()
                .body(new JobRunResponse(true, "Statistics job completed; %d rows recalculated".formatted(rows)));
    }
}

