package com.interviewreplay.pipeline;

import com.interviewreplay.common.JobType;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AnalysisJobMessage {
    private Long jobId;
    private Long interviewId;
    private JobType jobType;
    private boolean resumeAsrPolling;
}
