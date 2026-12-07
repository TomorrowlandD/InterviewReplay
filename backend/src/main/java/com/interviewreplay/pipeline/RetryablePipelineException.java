package com.interviewreplay.pipeline;

/**
 * Marks a transient pipeline failure that should be retried by RocketMQ
 * after rolling back analysis_job status from RUNNING to QUEUED.
 */
public class RetryablePipelineException extends RuntimeException {

    public RetryablePipelineException(String message) {
        super(message);
    }

    public RetryablePipelineException(String message, Throwable cause) {
        super(message, cause);
    }
}
