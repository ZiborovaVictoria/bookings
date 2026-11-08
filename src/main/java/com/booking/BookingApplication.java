package com.booking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Meeting-room booking service.
 * <p>
 * Contract-first API: the OpenAPI contract lives in
 * src/main/resources/openapi/booking-api.yaml and Maven generates the server
 * interfaces, DTOs, and the Java client into target/generated-sources.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class BookingApplication {

    public static void main(String[] args) {
        SpringApplication.run(BookingApplication.class, args);
    }
}
