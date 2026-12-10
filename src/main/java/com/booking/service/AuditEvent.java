package com.booking.service;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Audit event value object (section 12: records for event DTOs). Produced by
 * the web/service layers and consumed by {@link AuditService#record(AuditEvent)};
 * immutable and safe to hand to other threads or queues. The compact
 * constructor snapshots the metadata map so later caller mutation cannot
 * change a recorded event.
 *
 * @param actorId    authenticated user id (or "system"/"anonymous")
 * @param action     e.g. BOOKING_CREATED, ROOM_DISABLED
 * @param entityType e.g. ROOM, BOOKING, JOB
 * @param entityId   id of the affected entity, or null for jobs
 * @param occurredAt instant the action completed
 * @param metadata   optional structured metadata (normalized to empty, never null)
 */
public record AuditEvent(String actorId, String action, String entityType,
                         UUID entityId, Instant occurredAt, Map<String, Object> metadata) {

    public AuditEvent {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action is required");
        }
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
