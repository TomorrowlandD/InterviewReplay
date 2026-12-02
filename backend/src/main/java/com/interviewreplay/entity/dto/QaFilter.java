package com.interviewreplay.entity.dto;

import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;

public record QaFilter(
        QaCategory category,
        Boolean starredOnly,
        MasteryStatus masteryStatus) {
}
