package com.interviewreplay.resilience;

/**
 * Distributed token-bucket rate limiter abstraction.
 */
public interface TokenBucketRateLimiter {

    /**
     * Attempts to consume {@code requested} tokens from the bucket identified by {@code key}.
     *
     * @param key                   Redis key for the bucket
     * @param capacity              maximum burst capacity (tokens)
     * @param refillTokensPerSecond steady refill rate (tokens per second)
     * @param requested             tokens requested for this call
     * @return {@code true} if allowed (or Fail-Open on Redis failure), {@code false} if rate-limited
     */
    boolean tryAcquire(String key, double capacity, double refillTokensPerSecond, double requested);

    default boolean tryAcquire(String key, double capacity, double refillTokensPerSecond) {
        return tryAcquire(key, capacity, refillTokensPerSecond, 1.0);
    }
}
