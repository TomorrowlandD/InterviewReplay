package com.interviewreplay.integration.asr;

public interface AsrClient {
    String submitTask(String audioPresignedUrl);

    AsrTaskResult queryTask(String externalTaskId);
}
