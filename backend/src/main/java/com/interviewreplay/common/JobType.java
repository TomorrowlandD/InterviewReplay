package com.interviewreplay.common;

public enum JobType {
    TRANSCRIBE_AND_PROOFREAD,
    PROOFREAD_ONLY,
    EXTRACT_QA,
    GENERATE_SUMMARY;

    public boolean isMainPipeline() {
        return this != GENERATE_SUMMARY;
    }
}
