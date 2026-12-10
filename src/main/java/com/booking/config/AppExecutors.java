package com.booking.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application executors
 * <ul>
 *   <li>{@code ioExecutor}: virtual threads for blocking I/O - JDBC calls,
 *       HTTP calls, file access. Virtual threads are cheap to block; one
 *       thread per task scales to thousands of concurrent I/O waits without
 *       platform-thread starvation.</li>
 *   <li>{@code statisticsExecutor}: small BOUNDED platform-thread pool for
 *       CPU-bound statistics recalculation. Virtual threads give no benefit
 *       here (no blocking), and an unbounded pool would oversubscribe the CPU
 *       and starve the request-serving threads; the pool size is capped at
 *       availableProcessors - 1 so the sweep and the web layer share the box
 *       predictably.</li>
 * </ul>
 * Both pools are lifecycle-managed by Spring (close() on shutdown).
 */
@Configuration
public class AppExecutors {

    @Bean(destroyMethod = "close")
    ExecutorService ioExecutor() {
        // One virtual thread per submitted task; "close" waits for completion.
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean(destroyMethod = "close")
    ExecutorService statisticsExecutor() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Executors.newFixedThreadPool(Math.max(1, cores - 1));
    }
}
