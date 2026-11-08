package com.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Idempotent consumer bookkeeping: records that a given event has already been
 * processed by a named consumer, so redelivered events are skipped.
 */
@Entity
@Table(name = "processed_events")
@IdClass(ProcessedEvent.Pk.class)
public class ProcessedEvent {

    /**
     * Composite key (consumerName, eventId).
     */
    public static class Pk implements Serializable {

        private String consumerName;
        private UUID eventId;

        public Pk() {
            // JPA
        }

        public Pk(String consumerName, UUID eventId) {
            this.consumerName = consumerName;
            this.eventId = eventId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            Pk pk = (Pk) o;
            return Objects.equals(consumerName, pk.consumerName)
                    && Objects.equals(eventId, pk.eventId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(consumerName, eventId);
        }
    }

    @Id
    @Column(name = "consumer_name", nullable = false, length = 64)
    private String consumerName;

    @Id
    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedEvent() {
        // JPA
    }

    public ProcessedEvent(String consumerName, UUID eventId, Instant processedAt) {
        this.consumerName = consumerName;
        this.eventId = eventId;
        this.processedAt = processedAt;
    }

    public String getConsumerName() {
        return consumerName;
    }

    public UUID getEventId() {
        return eventId;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }
}
