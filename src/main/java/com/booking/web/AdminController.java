package com.booking.web;

import com.booking.api.AdminApi;
import com.booking.api.model.JobRunResponse;
import com.booking.service.AuditService;
import com.booking.service.StatisticsService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * REST adapter for the generated {@link AdminApi} contract.
 * <p>
 * Authentication is currently disabled: manual job execution is open to any caller.
 */
@RestController
public class AdminController implements AdminApi {

    private final StatisticsService statisticsService;
    private final AuditService auditService;

    public AdminController(StatisticsService statisticsService, AuditService auditService) {
        this.statisticsService = statisticsService;
        this.auditService = auditService;
    }

    @Override
    public ResponseEntity<JobRunResponse> runStatisticsJob() {
        int rows = statisticsService.recalculate();
        auditService.record("anonymous", "STATISTICS_JOB_RUN", "JOB", null,
                Map.of("rowsRecalculated", rows));
        return ResponseEntity.accepted()
                .body(new JobRunResponse(true, "Statistics job completed; %d rows recalculated".formatted(rows)));
    }
}
