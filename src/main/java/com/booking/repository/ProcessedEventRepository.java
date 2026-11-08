package com.booking.repository;

import com.booking.domain.ProcessedEvent;
import com.booking.domain.ProcessedEvent.Pk;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Repository for idempotent consumer bookkeeping.
 */
public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, Pk> {
}
