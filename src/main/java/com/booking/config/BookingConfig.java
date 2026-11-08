package com.booking.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Application-wide beans.
 * <p>
 * The embedded {@link Clock} is the single source of "now" for all business
 * logic - never Instant.now() directly - so time can be frozen or shifted in
 * tests.
 */
@Configuration
public class BookingConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
