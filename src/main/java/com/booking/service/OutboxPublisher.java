package com.booking.service;

import com.booking.config.BookingProperties;
import com.booking.domain.OutboxEvent;
import com.booking.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Publishes due outbox events. In this spike the "publication" is a log
 * statement (the Kafka starter is on the classpath for future use); the
 * important part is the transactional outbox bookkeeping: published_at,
 * attempt_count and next_attempt_at with exponential back-off.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository outboxEventRepository;
    private final BookingProperties properties;
    private final Clock clock;

    public OutboxPublisher(OutboxEventRepository outboxEventRepository,
                           BookingProperties properties,
                           Clock clock) {
        this.outboxEventRepository = outboxEventRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Scheduled poll of the outbox. Also callable manually.
     *
     * @return the number of events processed (published or retried)
     */
    @Transactional
    public int publishDue() {
        Instant now = clock.instant();
        List<OutboxEvent> due = outboxEventRepository
                .findTop50ByPublishedAtIsNullAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(now);
        for (OutboxEvent event : due) {
            try {
                publish(event);
                event.markPublished(now);
                log.info("Published outbox event {} ({}) for aggregate {}",
                        event.getId(), event.getEventType(), event.getAggregateId());
            } catch (Exception e) {
                long attempts = event.getAttemptCount() + 1L;
                if (attempts >= properties.outboxMaxAttempts()) {
                    log.error("Outbox event {} exceeded max attempts; giving up", event.getId(), e);
                    event.markFailed(now, now.plusSeconds(Long.MAX_VALUE / 2));
                } else {
                    long backoffSeconds = properties.outboxRetryDelay().toSeconds() * (1L << Math.min(attempts, 10));
                    event.markFailed(now, now.plusSeconds(backoffSeconds));
                    log.warn("Outbox event {} failed (attempt {}); next attempt at {}",
                            event.getId(), attempts, event.getNextAttemptAt(), e);
                }
            }
        }
        return due.size();
    }

    /**
     * Hook for the actual delivery mechanism (e.g. Kafka). Override or extend
     * when a broker is wired in.
     */
    protected void publish(OutboxEvent event) {
        log.info("[outbox] {} aggregate={} payload={}",
                event.getEventType(), event.getAggregateId(), event.getPayload());
    }

    @Scheduled(fixedDelayString = "${booking.outbox-poll-interval:PT30S}")
    void scheduledPublish() {
        publishDue();
    }
}
