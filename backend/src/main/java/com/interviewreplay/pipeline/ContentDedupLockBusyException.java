package com.interviewreplay.pipeline;

/**
 * Thrown when another worker holds the content deduplication lock for the same
 * (userId, audioMd5, audioFileSize) fingerprint. Extends RetryablePipelineException
 * so StageOneMqConsumer releases RUNNING -> QUEUED and leverages RocketMQ native delay retry.
 */
public class ContentDedupLockBusyException extends RetryablePipelineException {

    public ContentDedupLockBusyException(String message) {
        super(message);
    }
}
