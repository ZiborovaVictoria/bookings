package com.booking.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Configurable booking rules.
 *
 * @param maxDuration            maximum allowed booking duration (e.g. 8 hours)
 * @param confirmationWindow     how long before startsAt the confirmation
 *                               deadline is placed
 * @param minLeadTime            how far in the future a booking must start
 * @param expirySweepInterval    how often the expiry sweep runs
 * @param outboxPollInterval     how often the outbox publisher runs
 * @param outboxRetryDelay       delay before the next outbox publish attempt
 * @param outboxMaxAttempts      maximum outbox publish attempts
 * @param bookingRateLimit       maximum bookings one organizer may create per
 *                               rateLimitWindow
 * @param rateLimitWindow        sliding window for the booking rate limit
 * @param statisticsDaysBack     look-back window (days) for the statistics job
 */
@ConfigurationProperties(prefix = "booking")
public record BookingProperties(
        Duration maxDuration,
        Duration confirmationWindow,
        Duration minLeadTime,
        Duration expirySweepInterval,
        Duration outboxPollInterval,
        Duration outboxRetryDelay,
        int outboxMaxAttempts,
        int bookingRateLimit,
        Duration rateLimitWindow,
        int statisticsDaysBack) {

    public BookingProperties {
        if (maxDuration == null) {
            maxDuration = Duration.ofHours(8);
        }
        if (confirmationWindow == null) {
            confirmationWindow = Duration.ofHours(1);
        }
        if (minLeadTime == null) {
            minLeadTime = Duration.ZERO;
        }
        if (expirySweepInterval == null) {
            expirySweepInterval = Duration.ofMinutes(1);
        }
        if (outboxPollInterval == null) {
            outboxPollInterval = Duration.ofSeconds(30);
        }
        if (outboxRetryDelay == null) {
            outboxRetryDelay = Duration.ofMinutes(2);
        }
        if (outboxMaxAttempts <= 0) {
            outboxMaxAttempts = 10;
        }
        if (bookingRateLimit <= 0) {
            bookingRateLimit = 20;
        }
        if (rateLimitWindow == null) {
            rateLimitWindow = Duration.ofHours(1);
        }
        if (statisticsDaysBack <= 0) {
            statisticsDaysBack = 30;
        }
    }
}
