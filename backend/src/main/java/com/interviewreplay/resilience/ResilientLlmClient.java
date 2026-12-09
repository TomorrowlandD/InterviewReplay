package com.interviewreplay.resilience;

import com.interviewreplay.common.InterviewType;
import com.interviewreplay.config.AnalysisRateLimitProperties;
import com.interviewreplay.integration.llm.DeepSeekLlmClient;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.llm.QaExtractResult;
import com.interviewreplay.integration.llm.SummaryGenerateResult;
import com.interviewreplay.integration.llm.TranscriptPromptLine;
import com.interviewreplay.pipeline.PipelineExceptionClassifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Primary {@link LlmClient} decorator enforcing:
 * <ul>
 *   <li>Application-level exponential backoff + Full Jitter retry (outside)</li>
 *   <li>Egress Redis token-bucket rate limiting on every actual LLM HTTP attempt (inside)</li>
 *   <li>Bounded short wait on egress exhaustion before propagating
 *       {@link EgressRateLimitedException} directly to RocketMQ delayed retry</li>
 * </ul>
 */
@Service
@Primary
public class ResilientLlmClient implements LlmClient {

    private final LlmClient delegate;
    private final TokenBucketRateLimiter rateLimiter;
    private final AnalysisRateLimitProperties rateLimitProperties;
    private final ExponentialBackoffExecutor backoffExecutor;
    private final ExponentialBackoffExecutor.Sleeper sleeper;

    @Autowired
    public ResilientLlmClient(
            DeepSeekLlmClient delegate,
            TokenBucketRateLimiter rateLimiter,
            AnalysisRateLimitProperties rateLimitProperties,
            ExponentialBackoffExecutor backoffExecutor) {
        this((LlmClient) delegate, rateLimiter, rateLimitProperties, backoffExecutor, Thread::sleep);
    }

    public ResilientLlmClient(
            LlmClient delegate,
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
    public ProofreadResult proofreadTranscript(List<TranscriptPromptLine> lines) {
        return executeWithResilience("llm.proofreadTranscript", () -> delegate.proofreadTranscript(lines));
    }

    @Override
    public ProofreadResult proofreadTranscript(List<TranscriptPromptLine> lines, InterviewType interviewType) {
        return executeWithResilience(
                "llm.proofreadTranscript", () -> delegate.proofreadTranscript(lines, interviewType));
    }

    @Override
    public QaExtractResult extractQaList(List<TranscriptPromptLine> lines) {
        return executeWithResilience("llm.extractQaList", () -> delegate.extractQaList(lines));
    }

    @Override
    public QaExtractResult extractQaList(
            List<TranscriptPromptLine> lines,
            InterviewType interviewType,
            Map<String, String> speakerMapping) {
        return executeWithResilience(
                "llm.extractQaList", () -> delegate.extractQaList(lines, interviewType, speakerMapping));
    }

    @Override
    public SummaryGenerateResult generateSummary(
            List<TranscriptPromptLine> lines,
            InterviewType interviewType,
            Map<String, String> speakerMapping) {
        return executeWithResilience(
                "llm.generateSummary", () -> delegate.generateSummary(lines, interviewType, speakerMapping));
    }

    private <T> T executeWithResilience(String operationName, Supplier<T> action) {
        return backoffExecutor.execute(
                operationName,
                () -> {
                    acquireLlmTokenOrThrow();
                    return action.get();
                },
                PipelineExceptionClassifier::isRetryable);
    }

    private void acquireLlmTokenOrThrow() {
        if (!rateLimitProperties.isEnabled()) {
            return;
        }
        AnalysisRateLimitProperties.Egress egress = rateLimitProperties.getEgress();
        String bucketKey = rateLimitProperties.getKeyPrefix() + ":egress:llm";
        long maxWaitMs = Math.max(0L, egress.getMaxWaitMs());
        long pollIntervalMs = Math.max(10L, egress.getPollIntervalMs());
        long startNs = System.nanoTime();

        while (true) {
            if (rateLimiter.tryAcquire(bucketKey, egress.getLlmCapacity(), egress.getLlmRefillTokensPerSecond())) {
                return;
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            if (elapsedMs >= maxWaitMs) {
                throw new EgressRateLimitedException("deepseek", bucketKey, elapsedMs);
            }
            long sleepMs = Math.min(pollIntervalMs, maxWaitMs - elapsedMs);
            try {
                sleeper.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new EgressRateLimitedException("deepseek", bucketKey, elapsedMs);
            }
        }
    }
}
