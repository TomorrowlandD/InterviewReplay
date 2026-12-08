package com.interviewreplay.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.config.AnalysisRateLimitProperties;
import com.interviewreplay.config.AnalysisRetryProperties;
import com.interviewreplay.integration.ExternalApiException;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.llm.QaExtractResult;
import com.interviewreplay.integration.llm.TranscriptPromptLine;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class ResilientClientTest {

    private AnalysisRateLimitProperties rateLimitProps;
    private ExponentialBackoffExecutor backoffExecutor;

    @BeforeEach
    void setUp() {
        rateLimitProps = new AnalysisRateLimitProperties();
        rateLimitProps.setEnabled(true);
        rateLimitProps.setKeyPrefix("rl");
        rateLimitProps.getEgress().setAsrCapacity(4);
        rateLimitProps.getEgress().setAsrRefillTokensPerSecond(1.0);
        rateLimitProps.getEgress().setLlmCapacity(6);
        rateLimitProps.getEgress().setLlmRefillTokensPerSecond(2.0);
        rateLimitProps.getEgress().setMaxWaitMs(50L);
        rateLimitProps.getEgress().setPollIntervalMs(10L);

        AnalysisRetryProperties retryProps = new AnalysisRetryProperties();
        retryProps.setEnabled(true);
        retryProps.setMaxRetries(2);
        retryProps.setBaseDelayMs(500L);
        retryProps.setMaxDelayMs(4000L);
        backoffExecutor = new ExponentialBackoffExecutor(retryProps, ms -> {}, cap -> 0L);
    }

    @Test
    void asrSubmitRetriesTransientErrorAndReacquiresEgressTokenPerAttempt() {
        AsrClient delegate = mock(AsrClient.class);
        TokenBucketRateLimiter limiter = mock(TokenBucketRateLimiter.class);
        when(limiter.tryAcquire(eq("rl:egress:asr"), eq(4.0), eq(1.0))).thenReturn(true);

        AtomicInteger calls = new AtomicInteger();
        when(delegate.submitTask("https://audio.example/1")).thenAnswer(inv -> {
            if (calls.incrementAndGet() < 3) {
                throw new ExternalApiException("dashscope", "submitTask", 503, true, "DashScope HTTP 503", null);
            }
            return "task-ok";
        });

        ResilientAsrClient client = new ResilientAsrClient(delegate, limiter, rateLimitProps, backoffExecutor, ms -> {});
        assertThat(client.submitTask("https://audio.example/1")).isEqualTo("task-ok");
        assertThat(calls.get()).isEqualTo(3);
        verify(limiter, times(3)).tryAcquire("rl:egress:asr", 4.0, 1.0);
    }

    @Test
    void asrSubmitDoesNotRetryReadTimeoutOrClientError() {
        AsrClient delegate = mock(AsrClient.class);
        TokenBucketRateLimiter limiter = mock(TokenBucketRateLimiter.class);
        when(limiter.tryAcquire(eq("rl:egress:asr"), eq(4.0), eq(1.0))).thenReturn(true);

        ExternalApiException readTimeout = new ExternalApiException(
                "dashscope", "submitTask", null, false, "DashScope 请求超时",
                new ResourceAccessException("timeout", new SocketTimeoutException("Read timed out")));
        when(delegate.submitTask("https://audio.example/timeout")).thenThrow(readTimeout);

        ResilientAsrClient client = new ResilientAsrClient(delegate, limiter, rateLimitProps, backoffExecutor, ms -> {});
        assertThatThrownBy(() -> client.submitTask("https://audio.example/timeout")).isSameAs(readTimeout);
        verify(delegate, times(1)).submitTask("https://audio.example/timeout");
        verify(limiter, times(1)).tryAcquire("rl:egress:asr", 4.0, 1.0);
    }

    @Test
    void asrQueryIsExemptFromEgressRateLimitAndRetriesReadTimeout() {
        AsrClient delegate = mock(AsrClient.class);
        TokenBucketRateLimiter limiter = mock(TokenBucketRateLimiter.class);

        AtomicInteger calls = new AtomicInteger();
        AsrTaskResult expected = new AsrTaskResult(AsrTaskStatus.RUNNING, List.of(), null);
        when(delegate.queryTask("task-1")).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {
                throw new ExternalApiException(
                        "dashscope", "queryTask", null, true, "DashScope 请求超时",
                        new ResourceAccessException("timeout", new SocketTimeoutException("Read timed out")));
            }
            return expected;
        });

        ResilientAsrClient client = new ResilientAsrClient(delegate, limiter, rateLimitProps, backoffExecutor, ms -> {});
        assertThat(client.queryTask("task-1")).isEqualTo(expected);
        assertThat(calls.get()).isEqualTo(2);
        verify(limiter, never()).tryAcquire(anyString(), anyDouble(), anyDouble());
        verify(limiter, never()).tryAcquire(anyString(), anyDouble(), anyDouble(), anyDouble());
    }

    @Test
    void llmClientReacquiresEgressTokenPerRetryAndFastFailsOnNonRetryable() {
        LlmClient delegate = mock(LlmClient.class);
        TokenBucketRateLimiter limiter = mock(TokenBucketRateLimiter.class);
        when(limiter.tryAcquire(eq("rl:egress:llm"), eq(6.0), eq(2.0))).thenReturn(true);

        List<TranscriptPromptLine> lines = List.of(new TranscriptPromptLine(1, "0", "hello"));
        AtomicInteger extractCalls = new AtomicInteger();
        QaExtractResult expected = new QaExtractResult(List.of(), 10, 5, "stop");
        when(delegate.extractQaList(lines)).thenAnswer(inv -> {
            if (extractCalls.incrementAndGet() < 3) {
                throw new ExternalApiException("deepseek", "extractQaList", 429, true, "DeepSeek HTTP 429", null);
            }
            return expected;
        });

        ResilientLlmClient client = new ResilientLlmClient(delegate, limiter, rateLimitProps, backoffExecutor, ms -> {});
        assertThat(client.extractQaList(lines)).isEqualTo(expected);
        assertThat(extractCalls.get()).isEqualTo(3);
        verify(limiter, times(3)).tryAcquire("rl:egress:llm", 6.0, 2.0);

        ExternalApiException authError = new ExternalApiException(
                "deepseek", "proofreadTranscript", 401, false, "DeepSeek HTTP 401", null);
        when(delegate.proofreadTranscript(lines)).thenThrow(authError);
        assertThatThrownBy(() -> client.proofreadTranscript(lines)).isSameAs(authError);
        verify(delegate, times(1)).proofreadTranscript(lines);
    }

    @Test
    void egressExhaustionThrowsRateLimitedExceptionWithoutAppLevelRetry() {
        LlmClient delegate = mock(LlmClient.class);
        TokenBucketRateLimiter limiter = mock(TokenBucketRateLimiter.class);
        when(limiter.tryAcquire(eq("rl:egress:llm"), eq(6.0), eq(2.0))).thenReturn(false);

        AtomicInteger backoffSleeps = new AtomicInteger();
        AnalysisRetryProperties retryProps = new AnalysisRetryProperties();
        retryProps.setEnabled(true);
        retryProps.setMaxRetries(2);
        ExponentialBackoffExecutor trackingBackoff = new ExponentialBackoffExecutor(
                retryProps, ms -> backoffSleeps.incrementAndGet(), cap -> cap);

        ResilientLlmClient client = new ResilientLlmClient(delegate, limiter, rateLimitProps, trackingBackoff, Thread::sleep);
        List<TranscriptPromptLine> lines = List.of(new TranscriptPromptLine(1, "0", "hello"));

        assertThatThrownBy(() -> client.proofreadTranscript(lines))
                .isInstanceOf(EgressRateLimitedException.class);
        verify(delegate, never()).proofreadTranscript(lines);
        assertThat(backoffSleeps.get()).isZero();
    }

    @Test
    void llmClientDoesNotRetryReadTimeout() {
        LlmClient delegate = mock(LlmClient.class);
        TokenBucketRateLimiter limiter = mock(TokenBucketRateLimiter.class);
        when(limiter.tryAcquire(eq("rl:egress:llm"), eq(6.0), eq(2.0))).thenReturn(true);

        List<TranscriptPromptLine> lines = List.of(new TranscriptPromptLine(1, "0", "hello"));
        ExternalApiException readTimeout = new ExternalApiException(
                "deepseek", "proofreadTranscript", null, false, "DeepSeek 请求超时",
                new ResourceAccessException("timeout", new SocketTimeoutException("Read timed out")));
        when(delegate.proofreadTranscript(lines)).thenThrow(readTimeout);

        ResilientLlmClient client = new ResilientLlmClient(delegate, limiter, rateLimitProps, backoffExecutor, ms -> {});
        assertThatThrownBy(() -> client.proofreadTranscript(lines)).isSameAs(readTimeout);
        verify(delegate, times(1)).proofreadTranscript(lines);
        verify(limiter, times(1)).tryAcquire("rl:egress:llm", 6.0, 2.0);
    }
}
