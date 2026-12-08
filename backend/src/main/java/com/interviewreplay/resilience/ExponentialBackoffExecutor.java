package com.interviewreplay.resilience;

import com.interviewreplay.config.AnalysisRetryProperties;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongUnaryOperator;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Application-level retry executor using exponential backoff with AWS-style Full Jitter.
 * Never retries {@link EgressRateLimitedException}; those propagate directly to RocketMQ delayed retry.
 */
@Component
public class ExponentialBackoffExecutor {

    private static final Logger log = LoggerFactory.getLogger(ExponentialBackoffExecutor.class);

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final AnalysisRetryProperties properties;
    private final Sleeper sleeper;
    private final LongUnaryOperator jitterGenerator;

    @Autowired
    public ExponentialBackoffExecutor(AnalysisRetryProperties properties) {
        this(properties, Thread::sleep, bound -> bound <= 0 ? 0L : ThreadLocalRandom.current().nextLong(bound + 1L));
    }

    public ExponentialBackoffExecutor(
            AnalysisRetryProperties properties,
            Sleeper sleeper,
            LongUnaryOperator jitterGenerator) {
        this.properties = properties;
        this.sleeper = sleeper;
        this.jitterGenerator = jitterGenerator;
    }

    public <T> T execute(String operationName, Supplier<T> action, Predicate<Throwable> retryPredicate) {
        if (!properties.isEnabled() || properties.getMaxRetries() <= 0) {
            return action.get();
        }
        int maxRetries = properties.getMaxRetries();
        long baseDelayMs = Math.max(1L, properties.getBaseDelayMs());
        long maxDelayMs = Math.max(baseDelayMs, properties.getMaxDelayMs());

        int attempt = 0;
        while (true) {
            try {
                return action.get();
            } catch (EgressRateLimitedException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                if (attempt >= maxRetries || !retryPredicate.test(ex)) {
                    throw ex;
                }
                long cap = computeExponentialCap(baseDelayMs, maxDelayMs, attempt);
                long delayMs = Math.max(0L, Math.min(cap, jitterGenerator.applyAsLong(cap)));
                attempt++;
                log.warn("Transient failure on {} (attempt {}/{}), retrying after {}ms: {}",
                        operationName, attempt, maxRetries, delayMs, ex.getMessage());
                if (delayMs > 0) {
                    try {
                        sleeper.sleep(delayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ex;
                    }
                }
            }
        }
    }

    static long computeExponentialCap(long baseDelayMs, long maxDelayMs, int attempt) {
        int shift = Math.min(attempt, 20);
        long multiplier = 1L << shift;
        if (baseDelayMs > maxDelayMs / multiplier) {
            return maxDelayMs;
        }
        return Math.min(maxDelayMs, baseDelayMs * multiplier);
    }
}
