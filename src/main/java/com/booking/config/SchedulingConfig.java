package com.booking.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables scheduled jobs: the booking expiry sweep and the outbox publisher.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
