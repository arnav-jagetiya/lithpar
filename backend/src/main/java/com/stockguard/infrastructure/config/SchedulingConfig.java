package com.stockguard.infrastructure.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Centralized scheduling configuration for background workers ({@code !test} profiles).
 * <p>
 * Provides a Spring-owned {@link ThreadPoolTaskScheduler} with deterministic graceful shutdown
 * ordered ahead of datasource teardown via {@link SmartLifecycle} ({@code Integer.MAX_VALUE}),
 * preventing background threads from querying closed database pools during shutdown.
 * Can be disabled via {@code stockguard.scheduling.enabled=false}.
 */
@Configuration
@EnableScheduling
@Profile("!test")
@ConditionalOnProperty(
        name = "stockguard.scheduling.enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class SchedulingConfig implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(SchedulingConfig.class);

    @Bean(name = "stockguardTaskScheduler")
    public ThreadPoolTaskScheduler stockguardTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("stockguard-scheduler-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(5);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardPolicy());
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        taskRegistrar.setTaskScheduler(stockguardTaskScheduler());
    }

    /**
     * Stops {@code stockguardTaskScheduler} early during context shutdown (before DataSource destruction)
     * so no scheduled worker can start or continue database queries against a closed pool.
     */
    @Bean
    public SmartLifecycle stockguardSchedulerLifecycle(ThreadPoolTaskScheduler stockguardTaskScheduler) {
        return new SmartLifecycle() {
            private final AtomicBoolean running = new AtomicBoolean(false);

            @Override
            public void start() {
                running.set(true);
            }

            @Override
            public void stop() {
                if (running.compareAndSet(true, false)) {
                    log.info("Shutting down stockguardTaskScheduler gracefully before infrastructure teardown.");
                    stockguardTaskScheduler.shutdown();
                }
            }

            @Override
            public void stop(Runnable callback) {
                stop();
                callback.run();
            }

            @Override
            public boolean isRunning() {
                return running.get();
            }

            @Override
            public int getPhase() {
                return Integer.MAX_VALUE;
            }
        };
    }
}
