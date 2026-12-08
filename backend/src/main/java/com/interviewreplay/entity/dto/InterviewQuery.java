package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.ResultStatus;
import jakarta.validation.constraints.Positive;

public record InterviewQuery(
        String keyword,
        InterviewType interviewType,
        ResultStatus resultStatus,
        AnalysisStatus analysisStatus,
        @Positive Integer page,
        @Positive Integer size) {

    public InterviewQuery {
        page = page == null ? 1 : page;
        size = size == null ? 20 : size;
    }

    public InterviewQuery(
            String keyword,
            ResultStatus resultStatus,
            AnalysisStatus analysisStatus,
            Integer page,
            Integer size) {
        this(keyword, null, resultStatus, analysisStatus, page, size);
    }
}
