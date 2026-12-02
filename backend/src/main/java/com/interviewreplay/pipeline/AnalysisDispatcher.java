package com.interviewreplay.pipeline;

public interface AnalysisDispatcher {
    Long dispatchTranscribeAndProofread(Long interviewId);

    Long dispatchProofreadOnly(Long interviewId);

    Long dispatchExtractQa(Long interviewId, boolean confirmedOverwrite);

    Long dispatchRetry(Long interviewId);
}
