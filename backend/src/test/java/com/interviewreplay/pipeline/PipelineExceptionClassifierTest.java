package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.JsonParseException;
import com.interviewreplay.integration.ExternalApiException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class PipelineExceptionClassifierTest {

    @Test
    void respectsExternalApiExceptionRetryabilityEvenWhenCauseIsSocketTimeout() {
        ResourceAccessException readTimeout = new ResourceAccessException(
                "I/O error", new SocketTimeoutException("Read timed out"));
        ExternalApiException nonRetryableSubmitTimeout = new ExternalApiException(
                "dashscope", "submitTask", null, false, "DashScope 请求超时", readTimeout);
        ExternalApiException retryableQueryTimeout = new ExternalApiException(
                "dashscope", "queryTask", null, true, "DashScope 请求超时", readTimeout);

        assertThat(PipelineExceptionClassifier.isRetryable(nonRetryableSubmitTimeout)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(retryableQueryTimeout)).isTrue();
    }

    @Test
    void classifiesExternalApiHttpAndJsonErrorsAccurately() {
        ExternalApiException http500Retryable = new ExternalApiException(
                "deepseek", "extractQaList", 500, true, "DeepSeek HTTP 500", null);
        ExternalApiException http401NonRetryable = new ExternalApiException(
                "deepseek", "extractQaList", 401, false, "DeepSeek HTTP 401", null);
        ExternalApiException jsonError = new ExternalApiException(
                "deepseek", "extractQaList", null, false, "DeepSeek 返回无效 JSON",
                new JsonParseException(null, "unexpected char"));
        ExternalApiException connectError = new ExternalApiException(
                "dashscope", "submitTask", null, true, "DashScope 请求失败",
                new ResourceAccessException("connect", new ConnectException("Connection refused")));

        assertThat(PipelineExceptionClassifier.isRetryable(http500Retryable)).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(http401NonRetryable)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(jsonError)).isFalse();
        assertThat(PipelineExceptionClassifier.isRetryable(connectError)).isTrue();
    }

    @Test
    void recognizesHttp500InPlainMessageAndRetryablePipelineException() {
        assertThat(PipelineExceptionClassifier.isRetryable(new IllegalStateException("DeepSeek HTTP 500"))).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(new RetryablePipelineException("rate limited"))).isTrue();
        assertThat(PipelineExceptionClassifier.isRetryable(new IllegalStateException("segment 500 invalid"))).isFalse();
    }
}
