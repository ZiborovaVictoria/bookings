package com.booking.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the configuration record: the compact constructor must fall
 * back to documented defaults for null or invalid values (application.yaml
 * always supplies values, so these branches are only reachable in unit tests).
 */
class BookingPropertiesTest {

    @Test
    void nullAndInvalidValuesFallBackToDefaults() {
        BookingProperties properties = new BookingProperties(
                null, null, null, null, 0, null, 0);

        assertThat(properties.maxDuration()).isEqualTo(Duration.ofHours(8));
        assertThat(properties.confirmationWindow()).isEqualTo(Duration.ofHours(1));
        assertThat(properties.minLeadTime()).isEqualTo(Duration.ZERO);
        assertThat(properties.expirySweepInterval()).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.bookingRateLimit()).isEqualTo(20);
        assertThat(properties.rateLimitWindow()).isEqualTo(Duration.ofHours(1));
        assertThat(properties.statisticsDaysBack()).isEqualTo(30);
    }

    @Test
    void validValuesArePreserved() {
        BookingProperties properties = new BookingProperties(
                Duration.ofHours(2), Duration.ofMinutes(30), Duration.ofMinutes(15),
                Duration.ofSeconds(30), 5, Duration.ofMinutes(10), 7);

        assertThat(properties.maxDuration()).isEqualTo(Duration.ofHours(2));
        assertThat(properties.confirmationWindow()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.minLeadTime()).isEqualTo(Duration.ofMinutes(15));
        assertThat(properties.expirySweepInterval()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.bookingRateLimit()).isEqualTo(5);
        assertThat(properties.rateLimitWindow()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.statisticsDaysBack()).isEqualTo(7);
    }
}
