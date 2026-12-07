package com.interviewreplay.resilience;

import com.interviewreplay.pipeline.RetryablePipelineException;

/**
 * Thrown when an egress rate-limit token bucket remains exhausted after bounded short waiting.
 * Extends {@link RetryablePipelineException} so RocketMQ consumers roll back RUNNING -> QUEUED
 * and defer execution via native MQ delayed retries without triggering app-level backoff.
 */
public class EgressRateLimitedException extends RetryablePipelineException {

    private final String provider;
    private final String bucketKey;

    public EgressRateLimitedException(String provider, String bucketKey, long waitedMs) {
        super("外部接口出口限流(" + provider + ")，等待 " + waitedMs + "ms 后仍无可用配额");
        this.provider = provider;
        this.bucketKey = bucketKey;
    }

    public String getProvider() {
        return provider;
    }

    public String getBucketKey() {
        return bucketKey;
    }
}
