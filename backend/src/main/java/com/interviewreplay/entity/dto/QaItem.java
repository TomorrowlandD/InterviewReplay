package com.interviewreplay.entity.dto;

import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import java.time.LocalDateTime;

public record QaItem(
        Long id,
        int sortOrder,
        QaCategory category,
        String question,
        String answerSummary,
        Integer startSeqId,
        Integer endSeqId,
        Long startMs,
        Long endMs,
        String userNotes,
        String userReference,
        Boolean isStarred,
        MasteryStatus masteryStatus,
        QaSource source,
        LocalDateTime updatedAt) {
}
