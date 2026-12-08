package com.interviewreplay.resilience;

/**
 * Pass-through rate limiter used when {@code analysis.rate-limit.enabled=false}.
 */
public class NoopTokenBucketRateLimiter implements TokenBucketRateLimiter {

    @Override
    public boolean tryAcquire(String key, double capacity, double refillTokensPerSecond, double requested) {
        return true;
    }
}
