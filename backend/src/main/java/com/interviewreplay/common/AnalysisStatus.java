package com.interviewreplay.common;

public enum AnalysisStatus {
    PENDING,
    TRANSCODING,
    TRANSCRIBING,
    TRANSCRIBE_FAILED,
    PROOFREADING,
    PROOFREAD_FAILED,
    READY_FOR_EXTRACT,
    EXTRACTING,
    EXTRACT_FAILED,
    COMPLETED
}
