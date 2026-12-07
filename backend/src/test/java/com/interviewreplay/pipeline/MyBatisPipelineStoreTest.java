package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MyBatisPipelineStoreTest {

    private InterviewRecordMapper interviewRecordMapper;
    private AnalysisJobMapper analysisJobMapper;
    private MyBatisPipelineStore store;

    @BeforeAll
    static void initLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
    }

    @BeforeEach
    void setUp() {
        interviewRecordMapper = mock(InterviewRecordMapper.class);
        analysisJobMapper = mock(AnalysisJobMapper.class);
        store = new MyBatisPipelineStore(
                interviewRecordMapper,
                analysisJobMapper,
                mock(TranscriptSegmentMapper.class),
                mock(InterviewQaMapper.class));
    }

    @Test
    void claimQueuedJobReturnsTrueOnlyWhenSingleRowUpdated() {
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0);

        assertThat(store.claimQueuedJob(10L, JobStage.TRANSCODING, LocalDateTime.now())).isTrue();
        assertThat(store.claimQueuedJob(10L, JobStage.TRANSCODING, LocalDateTime.now())).isFalse();
    }

    @Test
    void releaseRunningJobToQueuedReturnsTrueOnlyWhenSingleRowUpdated() {
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0);

        assertThat(store.releaseRunningJobToQueued(10L, "transient network timeout")).isTrue();
        assertThat(store.releaseRunningJobToQueued(10L, "already released or terminal")).isFalse();
    }

    @Test
    void mqSendStatusTransitionsAndPendingQueryDelegateToMapper() {
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        assertThat(store.markJobMqSent(11L, "msg-001", LocalDateTime.now())).isTrue();
        assertThat(store.recordJobMqSendAttempt(12L, LocalDateTime.now())).isTrue();
        assertThat(store.markJobMqSendFailed(13L, "send exhausted", LocalDateTime.now())).isTrue();

        AnalysisJob pendingJob = new AnalysisJob();
        pendingJob.setId(14L);
        pendingJob.setInterviewId(2L);
        pendingJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        pendingJob.setStatus(JobStatus.QUEUED);
        pendingJob.setMqSendStatus(MqSendStatus.PENDING);
        when(analysisJobMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(pendingJob));

        List<AnalysisJob> results = store.findPendingMqJobsCreatedBefore(LocalDateTime.now(), 20);
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getId()).isEqualTo(14L);
    }

    @Test
    void markInterviewFailedIfLatestJobSkipsStaleJob() {
        AnalysisJob newerJob = new AnalysisJob();
        newerJob.setId(200L);
        newerJob.setInterviewId(5L);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(newerJob);

        boolean updated = store.markInterviewFailedIfLatestJob(
                5L, 100L, AnalysisStatus.TRANSCRIBE_FAILED, "old dlq error");

        assertThat(updated).isFalse();
        verify(interviewRecordMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void markInterviewFailedIfLatestJobUpdatesWhenJobMatchesLatest() {
        AnalysisJob latestJob = new AnalysisJob();
        latestJob.setId(200L);
        latestJob.setInterviewId(5L);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(latestJob);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        boolean updated = store.markInterviewFailedIfLatestJob(
                5L, 200L, AnalysisStatus.EXTRACT_FAILED, "dlq exhausted");

        assertThat(updated).isTrue();
    }
}
