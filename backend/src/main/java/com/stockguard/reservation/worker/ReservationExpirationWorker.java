package com.stockguard.reservation.worker;

import com.stockguard.infrastructure.metrics.StockGuardMetrics;
import com.stockguard.reservation.config.ReservationProperties;
import com.stockguard.reservation.dto.ExpirationBatchResult;
import com.stockguard.reservation.service.ReservationExpirationService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scheduled background worker executing automated reservation expiration sweeps.
 * Disabled in the {@code test} profile and honors graceful Spring context shutdown.
 */
@Component
@Profile("!test")
@ConditionalOnProperty(
        name = "stockguard.reservation.expiration.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class ReservationExpirationWorker implements ApplicationListener<ContextClosedEvent> {

    private static final Logger log = LoggerFactory.getLogger(ReservationExpirationWorker.class);

    private final ReservationExpirationService expirationService;
    private final ReservationProperties properties;
    private final StockGuardMetrics metrics;
    private final AtomicBoolean isShuttingDown = new AtomicBoolean(false);

    public ReservationExpirationWorker(
            ReservationExpirationService expirationService,
            ReservationProperties properties
    ) {
        this(expirationService, properties, null);
    }

    @Autowired
    public ReservationExpirationWorker(
            ReservationExpirationService expirationService,
            ReservationProperties properties,
            @Autowired(required = false) StockGuardMetrics metrics
    ) {
        this.expirationService = expirationService;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        requestShutdown();
    }

    @PreDestroy
    public void requestShutdown() {
        if (isShuttingDown.compareAndSet(false, true)) {
            log.info("Application context closing; stopping ReservationExpirationWorker.");
        }
    }

    @Scheduled(
            fixedDelayString = "${stockguard.reservation.expiration.fixed-delay-ms:30000}",
            initialDelayString = "${stockguard.reservation.expiration.initial-delay-ms:10000}"
    )
    public ExpirationBatchResult runExpirationSweep() {
        if (isShuttingDown.get()) {
            log.debug("Reservation expiration worker skipping sweep due to application shutdown.");
            return new ExpirationBatchResult(0, 0, 0, 0, 0);
        }
        if (!properties.getExpiration().isEnabled()) {
            log.debug("Reservation expiration worker is disabled by property.");
            return new ExpirationBatchResult(0, 0, 0, 0, 0);
        }

        try {
            log.debug("Starting scheduled reservation expiration sweep...");
            ExpirationBatchResult result = expirationService.sweepExpiredReservations();
            if (metrics != null && result != null) {
                metrics.recordReservationsExpired(result.successCount(), result.failureCount());
            }
            log.debug("Scheduled reservation expiration sweep completed: {}", result);
            return result;
        } catch (Exception ex) {
            log.error("Unexpected error in reservation expiration sweep: {}", ex.getMessage(), ex);
            if (metrics != null) {
                metrics.recordReservationsExpired(0, 1);
            }
            return new ExpirationBatchResult(0, 0, 0, 1, 0);
        }
    }
}
