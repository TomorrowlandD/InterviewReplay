package com.interviewreplay.integration.llm;

import com.interviewreplay.common.QaCategory;

public record ExtractedQa(
        QaCategory category,
        String question,
        String answerSummary,
        int startSeqId,
        int endSeqId) {
}
