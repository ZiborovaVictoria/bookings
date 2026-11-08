package com.booking.service;

import com.booking.domain.AuditLog;
import com.booking.repository.AuditLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * Writes audit trail entries for important actions (room/booking mutations,
 * job runs). Audit writes are independent transactions so a failure never
 * rolls back the business operation.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuditService(AuditLogRepository auditLogRepository,
                        ObjectMapper objectMapper,
                        Clock clock) {
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * Records an audit entry.
     *
     * @param actorId    authenticated user id (or "system" for jobs)
     * @param action     e.g. ROOM_CREATED, BOOKING_CONFIRMED
     * @param entityType e.g. ROOM, BOOKING
     * @param entityId   id of the affected entity
     * @param metadata   optional structured metadata
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String actorId, String action, String entityType,
                       UUID entityId, Map<String, Object> metadata) {
        try {
            String metadataJson = metadata == null ? null : objectMapper.writeValueAsString(metadata);
            auditLogRepository.save(new AuditLog(actorId, action, entityType,
                    entityId == null ? "n/a" : entityId.toString(), metadataJson, clock.instant()));
        } catch (Exception e) {
            // Audit must never break the main flow. Jackson 3 throws the
            // unchecked JacksonException, which is covered here as well.
            log.warn("Failed to write audit entry for action {}", action, e);
        }
    }
}
