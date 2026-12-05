package com.stockguard.reservation.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Spring configuration enabling reservation properties.
 * Scheduling is configured centrally in {@code SchedulingConfig}.
 */
@Configuration
@EnableConfigurationProperties(ReservationProperties.class)
public class ReservationConfig {
}
