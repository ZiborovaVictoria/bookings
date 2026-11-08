package com.booking.repository;

import com.booking.domain.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Repository for the audit trail.
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {
}
