package com.interviewreplay.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.interviewreplay.config.AnalysisRetryProperties;
import com.interviewreplay.integration.ExternalApiException;
import com.interviewreplay.pipeline.PipelineExceptionClassifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ExponentialBackoffExecutorTest {

    @Test
    void retriesRetryableErrorsUpToMaxRetriesWithExponentialCapsAndSucceeds() {
        AnalysisRetryProperties props = new AnalysisRetryProperties();
        props.setEnabled(true);
        props.setMaxRetries(2);
        props.setBaseDelayMs(500L);
        props.setMaxDelayMs(4000L);

        List<Long> slept = new ArrayList<>();
        List<Long> caps = new ArrayList<>();
        ExponentialBackoffExecutor executor = new ExponentialBackoffExecutor(
                props,
                slept::add,
                cap -> {
                    caps.add(cap);
                    return cap / 2;
                });

        AtomicInteger attempts = new AtomicInteger();
        String result = executor.execute(
                "llm.extractQaList",
                () -> {
                    if (attempts.incrementAndGet() < 3) {
                        throw new ExternalApiException("deepseek", "extractQaList", 503, true, "HTTP 503", null);
                    }
                    return "ok";
                },
                PipelineExceptionClassifier::isRetryable);

        assertThat(result).isEqualTo("ok");
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(caps).containsExactly(500L, 1000L);
        assertThat(slept).containsExactly(250L, 500L);
    }

    @Test
    void stopsAfterExhaustingMaxRetries() {
        AnalysisRetryProperties props = new AnalysisRetryProperties();
        props.setEnabled(true);
        props.setMaxRetries(2);
        props.setBaseDelayMs(500L);
        props.setMaxDelayMs(4000L);

        ExponentialBackoffExecutor executor = new ExponentialBackoffExecutor(props, ms -> {}, cap -> 0L);
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> executor.execute(
                "asr.queryTask",
                () -> {
                    attempts.incrementAndGet();
                    throw new ExternalApiException("dashscope", "queryTask", 502, true, "HTTP 502", null);
                },
                PipelineExceptionClassifier::isRetryable))
                .isInstanceOf(ExternalApiException.class)
                .hasMessage("HTTP 502");
        assertThat(attempts.get()).isEqualTo(3);
    }

    @Test
    void doesNotRetryNonRetryableOrEgressRateLimitedException() {
        AnalysisRetryProperties props = new AnalysisRetryProperties();
        props.setEnabled(true);
        props.setMaxRetries(2);

        List<Long> slept = new ArrayList<>();
        ExponentialBackoffExecutor executor = new ExponentialBackoffExecutor(props, slept::add, cap -> cap);

        AtomicInteger nonRetryableAttempts = new AtomicInteger();
        assertThatThrownBy(() -> executor.execute(
                "llm.extractQaList",
                () -> {
                    nonRetryableAttempts.incrementAndGet();
                    throw new ExternalApiException("deepseek", "extractQaList", 401, false, "HTTP 401", null);
                },
                PipelineExceptionClassifier::isRetryable))
                .isInstanceOf(ExternalApiException.class);
        assertThat(nonRetryableAttempts.get()).isEqualTo(1);
        assertThat(slept).isEmpty();

        AtomicInteger rateLimitedAttempts = new AtomicInteger();
        EgressRateLimitedException rateLimitEx = new EgressRateLimitedException("deepseek", "rl:egress:llm", 2000L);
        assertThat(PipelineExceptionClassifier.isRetryable(rateLimitEx)).isTrue();

        assertThatThrownBy(() -> executor.execute(
                "llm.extractQaList",
                () -> {
                    rateLimitedAttempts.incrementAndGet();
                    throw rateLimitEx;
                },
                ex -> true))
                .isSameAs(rateLimitEx);
        assertThat(rateLimitedAttempts.get()).isEqualTo(1);
        assertThat(slept).isEmpty();
    }

    @Test
    void bypassesRetryWhenDisabled() {
        AnalysisRetryProperties props = new AnalysisRetryProperties();
        props.setEnabled(false);
        props.setMaxRetries(3);

        ExponentialBackoffExecutor executor = new ExponentialBackoffExecutor(props, ms -> {}, cap -> cap);
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> executor.execute(
                "llm.proofread",
                () -> {
                    attempts.incrementAndGet();
                    throw new ExternalApiException("deepseek", "proofread", 503, true, "HTTP 503", null);
                },
                ex -> true))
                .isInstanceOf(ExternalApiException.class);
        assertThat(attempts.get()).isEqualTo(1);
    }
}
