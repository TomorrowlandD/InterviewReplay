package com.interviewreplay.integration;

/**
 * Structured exception for external HTTP API calls (DashScope ASR, DeepSeek LLM).
 * Preserves the original cause and explicitly carries retryability metadata so that
 * both application-level backoff and MQ-level classification make consistent decisions.
 */
public class ExternalApiException extends RuntimeException {

    private final String provider;
    private final String operation;
    private final Integer httpStatus;
    private final boolean retryable;

    public ExternalApiException(
            String provider,
            String operation,
            Integer httpStatus,
            boolean retryable,
            String message,
            Throwable cause) {
        super(message, cause);
        this.provider = provider;
        this.operation = operation;
        this.httpStatus = httpStatus;
        this.retryable = retryable;
    }

    public String getProvider() {
        return provider;
    }

    public String getOperation() {
        return operation;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
