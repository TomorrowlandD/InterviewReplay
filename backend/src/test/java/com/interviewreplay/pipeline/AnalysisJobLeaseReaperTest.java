package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnalysisJobLeaseReaperTest {

    private InMemoryPipelineStore store;
    private RocketMqAnalysisDispatcher dispatcher;
    private AnalysisRecoveryProperties properties;
    private AnalysisJobLeaseReaper reaper;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        dispatcher = mock(RocketMqAnalysisDispatcher.class);
        properties = new AnalysisRecoveryProperties();
        properties.setLeaseEnabled(true);
        properties.setMaxRecoveryAttempts(3);
        properties.setReaperBatchSize(50);
        reaper = new AnalysisJobLeaseReaper(
                store, dispatcher, properties, InMemoryPipelineStore.newTransactionManager());
    }

    @Test
    void reclaimsExpiredRunningJobAndResumesAsrPollingWhenExternalTaskIdPresent() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCRIBING);
        LocalDateTime now = LocalDateTime.of(2026, 12, 8, 10, 0, 0);
        AnalysisJob job = insertRunningJob(
                record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCRIBING,
                "asr-ext-99", 1, 0, now.minusSeconds(10));

        int handled = reaper.reapExpiredJobs(now);

        assertThat(handled).isEqualTo(1);
        AnalysisJob updated = store.findJobById(job.getId());
        assertThat(updated.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(updated.getExecutionVersion()).isEqualTo(2);
        assertThat(updated.getRecoveryCount()).isEqualTo(1);
        assertThat(updated.getLeaseExpireAt()).isNull();
        assertThat(updated.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
        assertThat(updated.getMqSendRetryCount()).isZero();
        verify(dispatcher, times(1))
                .sendAsync(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, true);
    }

    @Test
    void reclaimsExpiredRunningJobWithoutResumeFlagWhenNotInTranscribingWithTaskId() {
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING);
        LocalDateTime now = LocalDateTime.of(2026, 12, 8, 10, 0, 0);
        AnalysisJob job = insertRunningJob(
                record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.PROOFREADING,
                "asr-ext-99", 1, 1, now.minusSeconds(5));

        int handled = reaper.reapExpiredJobs(now);

        assertThat(handled).isEqualTo(1);
        AnalysisJob updated = store.findJobById(job.getId());
        assertThat(updated.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(updated.getExecutionVersion()).isEqualTo(2);
        assertThat(updated.getRecoveryCount()).isEqualTo(2);
        verify(dispatcher, times(1))
                .sendAsync(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
    }

    @Test
    void marksJobFailedAndUpdatesInterviewWhenRecoveryAttemptsExhausted() {
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING);
        LocalDateTime now = LocalDateTime.of(2026, 12, 8, 10, 0, 0);
        AnalysisJob job = insertRunningJob(
                record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.PROOFREADING,
                null, 4, 3, now.minusSeconds(30));

        int handled = reaper.reapExpiredJobs(now);

        assertThat(handled).isEqualTo(1);
        AnalysisJob updated = store.findJobById(job.getId());
        assertThat(updated.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(updated.getExecutionVersion()).isEqualTo(5);
        assertThat(updated.getLeaseExpireAt()).isNull();
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.PROOFREAD_FAILED);
        verify(dispatcher, never()).sendAsync(any(), any(), any(), anyBoolean());
    }

    @Test
    void ignoresHealthyUnexpiredRunningJobsAndCancelsDeletedInterviewJobs() {
        InterviewRecord healthyRecord = saveInterview(AnalysisStatus.TRANSCODING);
        InterviewRecord deletedRecord = saveInterview(AnalysisStatus.TRANSCODING);
        deletedRecord.setDeleted(true);

        LocalDateTime now = LocalDateTime.of(2026, 12, 8, 10, 0, 0);
        AnalysisJob healthyJob = insertRunningJob(
                healthyRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING,
                null, 1, 0, now.plusSeconds(120));
        AnalysisJob deletedJob = insertRunningJob(
                deletedRecord.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING,
                null, 1, 0, now.minusSeconds(10));

        int handled = reaper.reapExpiredJobs(now);

        assertThat(handled).isEqualTo(1);
        assertThat(store.findJobById(healthyJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(healthyJob.getId()).getExecutionVersion()).isEqualTo(1);
        assertThat(store.findJobById(deletedJob.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
        verify(dispatcher, never()).sendAsync(eq(healthyJob.getId()), any(), any(), anyBoolean());
        verify(dispatcher, never()).sendAsync(eq(deletedJob.getId()), any(), any(), anyBoolean());
    }

    private InterviewRecord saveInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("ReaperCo");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        return store.saveInterview(record);
    }

    private AnalysisJob insertRunningJob(
            Long interviewId,
            JobType type,
            JobStage stage,
            String externalTaskId,
            int executionVersion,
            int recoveryCount,
            LocalDateTime leaseExpireAt) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(JobStatus.RUNNING);
        job.setCurrentStage(stage);
        job.setExternalTaskId(externalTaskId);
        job.setExecutionVersion(executionVersion);
        job.setRecoveryCount(recoveryCount);
        job.setLeaseExpireAt(leaseExpireAt);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        store.insertJob(job);
        return job;
    }
}
