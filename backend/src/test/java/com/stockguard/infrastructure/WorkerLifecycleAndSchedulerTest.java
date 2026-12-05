package com.stockguard.infrastructure;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.infrastructure.config.SchedulingConfig;
import com.stockguard.inventory.config.ReconciliationProperties;
import com.stockguard.inventory.service.DiscrepancyManagementService;
import com.stockguard.inventory.service.InventoryReconciliationService;
import com.stockguard.inventory.worker.ScheduledReconciliationWorker;
import com.stockguard.order.repository.JdbcOrderOperations;
import com.stockguard.reservation.config.ReservationConfig;
import com.stockguard.reservation.config.ReservationProperties;
import com.stockguard.reservation.dto.ExpirationBatchResult;
import com.stockguard.reservation.repository.JdbcReservationOperations;
import com.stockguard.reservation.service.ReservationExpirationService;
import com.stockguard.reservation.worker.ReservationExpirationWorker;
import com.stockguard.shared.idempotency.IdempotencyCleanupWorker;
import com.stockguard.shared.lock.PostgresAdvisoryLockService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkerLifecycleAndSchedulerTest {

    @Configuration
    @EnableConfigurationProperties({ReservationProperties.class, ReconciliationProperties.class})
    static class SchedulerTestBeans {
        @Bean
        ReservationExpirationService reservationExpirationService(CountDownLatch firstTickLatch, AtomicInteger sweepCalls) {
            ReservationExpirationService service = Mockito.mock(ReservationExpirationService.class);
            when(service.sweepExpiredReservations()).thenAnswer(inv -> {
                sweepCalls.incrementAndGet();
                firstTickLatch.countDown();
                return new ExpirationBatchResult(0, 0, 0, 0, 1);
            });
            return service;
        }

        @Bean
        ReservationExpirationWorker reservationExpirationWorker(
                ReservationExpirationService service,
                ReservationProperties properties
        ) {
            return new ReservationExpirationWorker(service, properties);
        }
    }

    @Test
    @DisplayName("SchedulingConfig owns ThreadPoolTaskScheduler, executes sweeps, and terminates threads cleanly on close")
    void schedulerStartsAndShutsDownCleanlyOnContextClose() throws Exception {
        CountDownLatch firstTickLatch = new CountDownLatch(1);
        AtomicInteger sweepCalls = new AtomicInteger(0);

        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        env.setProperty("stockguard.scheduling.enabled", "true");
        env.setProperty("stockguard.reservation.expiration.enabled", "true");
        env.setProperty("stockguard.reservation.expiration.initial-delay-ms", "10");
        env.setProperty("stockguard.reservation.expiration.fixed-delay-ms", "25");
        context.setEnvironment(env);

        context.registerBean(CountDownLatch.class, () -> firstTickLatch);
        context.registerBean(AtomicInteger.class, () -> sweepCalls);
        context.register(SchedulingConfig.class, ReservationConfig.class, SchedulerTestBeans.class);
        context.refresh();

        ThreadPoolTaskScheduler scheduler = context.getBean("stockguardTaskScheduler", ThreadPoolTaskScheduler.class);
        assertThat(scheduler.getScheduledThreadPoolExecutor().isShutdown()).isFalse();

        assertThat(firstTickLatch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(sweepCalls.get()).isGreaterThanOrEqualTo(1);

        context.close();

        assertThat(scheduler.getScheduledThreadPoolExecutor().isShutdown()).isTrue();
        assertThat(scheduler.getScheduledThreadPoolExecutor().isTerminated()).isTrue();

        int callsAtClose = sweepCalls.get();
        Thread.sleep(100);
        assertThat(sweepCalls.get()).isEqualTo(callsAtClose);
    }

    @Test
    @DisplayName("SchedulingConfig is disabled when stockguard.scheduling.enabled=false")
    void schedulerNotRegisteredWhenDisabled() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        env.setProperty("stockguard.scheduling.enabled", "false");
        context.setEnvironment(env);
        context.register(SchedulingConfig.class);
        context.refresh();

        assertThat(context.getBeansOfType(ThreadPoolTaskScheduler.class)).isEmpty();
        context.close();
    }

    @Test
    @DisplayName("ReservationExpirationService aborts batch immediately when candidate query fails before selection")
    void expirationServiceAbortsOnCandidateSelectionFailure() {
        JdbcReservationOperations jdbcRes = mock(JdbcReservationOperations.class);
        JdbcOrderOperations jdbcOrder = mock(JdbcOrderOperations.class);
        AuditLogService auditLog = mock(AuditLogService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        ReservationProperties props = new ReservationProperties();
        props.getExpiration().setBatchSize(50);

        when(jdbcRes.findNextExpiredCandidate(any(), any()))
                .thenThrow(new DataAccessResourceFailureException("Simulated closed pool / connection refused"));

        ReservationExpirationService service = new ReservationExpirationService(
                jdbcRes, jdbcOrder, props, txManager, auditLog
        );

        ExpirationBatchResult result = service.sweepExpiredReservations();

        // Must stop after 1 failure instead of looping batchSize (50) times
        assertThat(result.examinedCount()).isEqualTo(1);
        assertThat(result.failureCount()).isEqualTo(1);
        verify(jdbcRes, times(1)).findNextExpiredCandidate(any(), any());
    }

    @Test
    @DisplayName("Workers honor @PreDestroy shutdown signal even outside ContextClosedEvent")
    void workersHonorPreDestroyShutdownSignal() {
        PostgresAdvisoryLockService lockService = mock(PostgresAdvisoryLockService.class);
        InventoryReconciliationService reconService = mock(InventoryReconciliationService.class);
        DiscrepancyManagementService discService = mock(DiscrepancyManagementService.class);
        ReconciliationProperties reconProps = new ReconciliationProperties();
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

        ScheduledReconciliationWorker reconWorker = new ScheduledReconciliationWorker(
                lockService, reconService, discService, reconProps, jdbcTemplate
        );
        reconWorker.requestShutdown();
        reconWorker.scheduledSweep();
        verifyNoInteractions(lockService);

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        IdempotencyCleanupWorker cleanupWorker = new IdempotencyCleanupWorker(jdbcTemplate, txManager, true);
        cleanupWorker.requestShutdown();
        IdempotencyCleanupWorker.CleanupResult cleanupResult = cleanupWorker.runCleanup();
        assertThat(cleanupResult.abortedByShutdown()).isTrue();
        verifyNoInteractions(jdbcTemplate);
    }
}
