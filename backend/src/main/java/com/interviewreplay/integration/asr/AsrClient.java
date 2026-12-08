package com.interviewreplay.integration.asr;

public interface AsrClient {
    String submitTask(String audioPresignedUrl);

    default String submitTask(String audioPresignedUrl, Integer speakerCount) {
        return submitTask(audioPresignedUrl);
    }

    AsrTaskResult queryTask(String externalTaskId);
}
