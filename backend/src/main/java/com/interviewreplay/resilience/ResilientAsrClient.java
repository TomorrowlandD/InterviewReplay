package com.interviewreplay.resilience;

import com.interviewreplay.config.AnalysisRateLimitProperties;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.DashScopeParaformerClient;
import com.interviewreplay.pipeline.PipelineExceptionClassifier;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Primary {@link AsrClient} decorator adding:
 * <ul>
 *   <li>Application-level exponential backoff + Full Jitter retry (outside)</li>
 *   <li>Egress Redis token-bucket rate limiting on {@code submitTask} (inside);
 *       read-only {@code queryTask} polling is exempted from egress quota</li>
 *   <li>Bounded short wait on egress exhaustion before propagating
 *       {@link EgressRateLimitedException} directly to RocketMQ delayed retry</li>
 * </ul>
 */
@Service
@Primary
public class ResilientAsrClient implements AsrClient {

    private final AsrClient delegate;
    private final TokenBucketRateLimiter rateLimiter;
    private final AnalysisRateLimitProperties rateLimitProperties;
    private final ExponentialBackoffExecutor backoffExecutor;
    private final ExponentialBackoffExecutor.Sleeper sleeper;

    @Autowired
    public ResilientAsrClient(
            DashScopeParaformerClient delegate,
            TokenBucketRateLimiter rateLimiter,
            AnalysisRateLimitProperties rateLimitProperties,
            ExponentialBackoffExecutor backoffExecutor) {
        this((AsrClient) delegate, rateLimiter, rateLimitProperties, backoffExecutor, Thread::sleep);
    }

    public ResilientAsrClient(
            AsrClient delegate,
            TokenBucketRateLimiter rateLimiter,
            AnalysisRateLimitProperties rateLimitProperties,
            ExponentialBackoffExecutor backoffExecutor,
            ExponentialBackoffExecutor.Sleeper sleeper) {
        this.delegate = delegate;
        this.rateLimiter = rateLimiter;
        this.rateLimitProperties = rateLimitProperties;
        this.backoffExecutor = backoffExecutor;
        this.sleeper = sleeper;
    }

    @Override
    public String submitTask(String audioPresignedUrl) {
        return backoffExecutor.execute(
                "asr.submitTask",
                () -> {
                    acquireAsrSubmitTokenOrThrow();
                    return delegate.submitTask(audioPresignedUrl);
                },
                PipelineExceptionClassifier::isRetryable);
    }

    @Override
    public String submitTask(String audioPresignedUrl, Integer speakerCount) {
        return backoffExecutor.execute(
                "asr.submitTask",
                () -> {
                    acquireAsrSubmitTokenOrThrow();
                    return delegate.submitTask(audioPresignedUrl, speakerCount);
                },
                PipelineExceptionClassifier::isRetryable);
    }

    @Override
    public AsrTaskResult queryTask(String externalTaskId) {
        // Read-only polling is exempted from egress token bucket so 3s polls never starve new submissions.
        return backoffExecutor.execute(
                "asr.queryTask",
                () -> delegate.queryTask(externalTaskId),
                PipelineExceptionClassifier::isRetryable);
    }

    private void acquireAsrSubmitTokenOrThrow() {
        if (!rateLimitProperties.isEnabled()) {
            return;
        }
        AnalysisRateLimitProperties.Egress egress = rateLimitProperties.getEgress();
        String bucketKey = rateLimitProperties.getKeyPrefix() + ":egress:asr";
        long maxWaitMs = Math.max(0L, egress.getMaxWaitMs());
        long pollIntervalMs = Math.max(10L, egress.getPollIntervalMs());
        long startNs = System.nanoTime();

        while (true) {
            if (rateLimiter.tryAcquire(bucketKey, egress.getAsrCapacity(), egress.getAsrRefillTokensPerSecond())) {
                return;
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            if (elapsedMs >= maxWaitMs) {
                throw new EgressRateLimitedException("dashscope", bucketKey, elapsedMs);
            }
            long sleepMs = Math.min(pollIntervalMs, maxWaitMs - elapsedMs);
            try {
                sleeper.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new EgressRateLimitedException("dashscope", bucketKey, elapsedMs);
            }
        }
    }
}
