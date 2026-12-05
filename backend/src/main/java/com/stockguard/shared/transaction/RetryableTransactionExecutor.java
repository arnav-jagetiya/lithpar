package com.stockguard.shared.transaction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Non-transactional orchestrator executing each attempt inside a fresh
 * {@link TransactionDefinition#PROPAGATION_REQUIRES_NEW} boundary and retrying bounded
 * transient PostgreSQL concurrency failures (deadlock {@code 40P01}, serialization
 * failure {@code 40001}, or lock timeout {@code 55P03}) with jittered exponential backoff.
 */
@Component
public class RetryableTransactionExecutor {

    private static final Logger log = LoggerFactory.getLogger(RetryableTransactionExecutor.class);

    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    private static final long BASE_BACKOFF_MS = 25L;

    private final PlatformTransactionManager transactionManager;

    public RetryableTransactionExecutor(PlatformTransactionManager transactionManager) {
        this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager must not be null");
    }

    public <T> T executeWithRetry(String operationName, Supplier<T> transactionalWork) {
        return executeWithRetry(operationName, DEFAULT_MAX_ATTEMPTS, transactionalWork);
    }

    public <T> T executeWithRetry(String operationName, int maxAttempts, Supplier<T> transactionalWork) {
        Objects.requireNonNull(transactionalWork, "transactionalWork must not be null");
        int effectiveMaxAttempts = Math.max(1, maxAttempts);

        for (int attempt = 1; ; attempt++) {
            try {
                TransactionTemplate template = new TransactionTemplate(transactionManager);
                template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                return template.execute(status -> transactionalWork.get());
            } catch (RuntimeException ex) {
                if (attempt < effectiveMaxAttempts && isTransientLockFailure(ex)) {
                    log.warn(
                            "Transient concurrency failure on '{}' attempt {}/{}: {}. Retrying in fresh REQUIRES_NEW transaction...",
                            operationName,
                            attempt,
                            effectiveMaxAttempts,
                            ex.getMessage()
                    );
                    sleepWithBackoff(attempt, operationName);
                } else {
                    throw ex;
                }
            }
        }
    }

    public static boolean isTransientLockFailure(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof DeadlockLoserDataAccessException
                    || current instanceof CannotAcquireLockException
                    || current instanceof PessimisticLockingFailureException) {
                return true;
            }
            if (current instanceof SQLException sqlEx) {
                String state = sqlEx.getSQLState();
                if ("40P01".equals(state) || "40001".equals(state) || "55P03".equals(state)) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private void sleepWithBackoff(int attempt, String operationName) {
        long delayMs = (BASE_BACKOFF_MS * attempt) + ThreadLocalRandom.current().nextLong(25L);
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying operation '" + operationName + "'", ie);
        }
    }
}
