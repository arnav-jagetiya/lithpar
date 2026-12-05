package com.stockguard.shared.idempotency;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scheduled maintenance worker implementing two-tier idempotency retention per ADR-007:
 * <ol>
 *   <li>Prunes {@code response_body} on expired {@code COMPLETED} rows and transitions them to {@code EXPIRED_TOMBSTONE} (bounded {@code LIMIT 1000} batches).</li>
 *   <li>Deletes rows whose {@code tombstone_expires_at} has elapsed (bounded {@code LIMIT 1000} batches).</li>
 * </ol>
 */
@Component
@Profile("!test")
public class IdempotencyCleanupWorker implements ApplicationListener<ContextClosedEvent> {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanupWorker.class);
    public static final int DEFAULT_BATCH_SIZE = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final boolean enabled;
    private final AtomicBoolean isShuttingDown = new AtomicBoolean(false);

    @Autowired
    public IdempotencyCleanupWorker(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            @Value("${stockguard.idempotency.cleanup.enabled:true}") boolean enabled
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager must not be null");
        this.enabled = enabled;
    }

    public record CleanupResult(int transitionedToTombstone, int purgedTombstones, boolean abortedByShutdown) {}

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        requestShutdown();
    }

    @PreDestroy
    public void requestShutdown() {
        if (isShuttingDown.compareAndSet(false, true)) {
            log.info("Application context closing; stopping IdempotencyCleanupWorker.");
        }
    }

    @Scheduled(cron = "${stockguard.idempotency.cleanup.cron:0 30 2 * * *}", zone = "UTC")
    public void scheduledCleanup() {
        if (isShuttingDown.get() || !enabled) {
            return;
        }
        runCleanup(DEFAULT_BATCH_SIZE);
    }

    public CleanupResult runCleanup() {
        return runCleanup(DEFAULT_BATCH_SIZE);
    }

    public CleanupResult runCleanup(int batchSize) {
        int effectiveBatchSize = Math.max(1, Math.min(batchSize, DEFAULT_BATCH_SIZE));
        if (isShuttingDown.get()) {
            return new CleanupResult(0, 0, true);
        }

        int totalTransitioned = 0;
        while (!isShuttingDown.get()) {
            int updated = transitionExpiredReplayBatch(effectiveBatchSize);
            totalTransitioned += updated;
            if (updated < effectiveBatchSize) {
                break;
            }
        }

        if (isShuttingDown.get()) {
            return new CleanupResult(totalTransitioned, 0, true);
        }

        int totalPurged = 0;
        while (!isShuttingDown.get()) {
            int deleted = deleteExpiredTombstonesBatch(effectiveBatchSize);
            totalPurged += deleted;
            if (deleted < effectiveBatchSize) {
                break;
            }
        }

        if (totalTransitioned > 0 || totalPurged > 0) {
            log.info("Idempotency cleanup completed: transitioned {} records to EXPIRED_TOMBSTONE, purged {} expired tombstones.",
                    totalTransitioned, totalPurged);
        }

        return new CleanupResult(totalTransitioned, totalPurged, isShuttingDown.get());
    }

    public boolean isShuttingDown() {
        return isShuttingDown.get();
    }

    private int transitionExpiredReplayBatch(int batchSize) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Integer count = template.execute(status -> jdbcTemplate.update("""
                UPDATE idempotency_records
                SET state = 'EXPIRED_TOMBSTONE',
                    response_body = NULL
                WHERE id IN (
                    SELECT id
                    FROM idempotency_records
                    WHERE state = 'COMPLETED'
                      AND expires_at < CURRENT_TIMESTAMP
                    ORDER BY expires_at ASC
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                );
                """, batchSize));
        return count != null ? count : 0;
    }

    private int deleteExpiredTombstonesBatch(int batchSize) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Integer count = template.execute(status -> jdbcTemplate.update("""
                DELETE FROM idempotency_records
                WHERE id IN (
                    SELECT id
                    FROM idempotency_records
                    WHERE tombstone_expires_at < CURRENT_TIMESTAMP
                    ORDER BY tombstone_expires_at ASC
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                );
                """, batchSize));
        return count != null ? count : 0;
    }
}
