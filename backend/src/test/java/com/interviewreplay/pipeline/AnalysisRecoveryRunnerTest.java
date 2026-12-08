package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import org.springframework.beans.factory.ObjectProvider;

class AnalysisRecoveryRunnerTest {

    private InMemoryPipelineStore store;
    private RocketMqAnalysisDispatcher mqDispatcher;
    private AnalysisJobLeaseReaper leaseReaper;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        mqDispatcher = mock(RocketMqAnalysisDispatcher.class);
        AnalysisRecoveryProperties props = new AnalysisRecoveryProperties();
        props.setLeaseEnabled(true);
        props.setMaxRecoveryAttempts(3);
        leaseReaper = new AnalysisJobLeaseReaper(
                store, mqDispatcher, props, InMemoryPipelineStore.newTransactionManager());
    }

    @Test
    @SuppressWarnings("unchecked")
    void rocketMqModeProtectsQueuedAndHealthyRunningJobsAndDelegatesExpiredJobsToLeaseReaper() {
        InterviewRecord queuedRec = saveInterview(AnalysisStatus.TRANSCODING);
        InterviewRecord healthyRunningRec = saveInterview(AnalysisStatus.TRANSCRIBING);
        InterviewRecord expiredRunningRec = saveInterview(AnalysisStatus.PROOFREADING);

        LocalDateTime now = LocalDateTime.now();
        AnalysisJob queuedJob = insertJob(queuedRec.getId(), JobStatus.QUEUED, JobStage.TRANSCODING, null, 0);
        AnalysisJob healthyJob = insertJob(
                healthyRunningRec.getId(), JobStatus.RUNNING, JobStage.TRANSCRIBING, now.plusMinutes(4), 1);
        AnalysisJob expiredJob = insertJob(
                expiredRunningRec.getId(), JobStatus.RUNNING, JobStage.PROOFREADING, now.minusMinutes(1), 1);

        ObjectProvider<AnalysisJobLeaseReaper> reaperProvider = mock(ObjectProvider.class);
        when(reaperProvider.getIfAvailable()).thenReturn(leaseReaper);

        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store,
                mqDispatcher,
                InMemoryPipelineStore.newTransactionManager(),
                null,
                null,
                reaperProvider,
                "rocketmq");

        runner.recoverIncompleteJobs();

        // QUEUED and healthy RUNNING jobs MUST remain untouched!
        assertThat(store.findJobById(queuedJob.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(store.findInterviewById(queuedRec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCODING);

        assertThat(store.findJobById(healthyJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(healthyJob.getId()).getExecutionVersion()).isEqualTo(1);

        // Expired zombie RUNNING job MUST be reclaimed and re-dispatched by LeaseReaper!
        AnalysisJob reclaimed = store.findJobById(expiredJob.getId());
        assertThat(reclaimed.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(reclaimed.getExecutionVersion()).isEqualTo(2);
        assertThat(reclaimed.getRecoveryCount()).isEqualTo(1);
        verify(mqDispatcher, times(1))
                .sendAsync(expiredJob.getId(), expiredRunningRec.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
    }

    @Test
    void threadPoolModeRetainsLegacyRestartRecoveryBehavior() {
        InterviewRecord queuedRec = saveInterview(AnalysisStatus.TRANSCODING);
        AnalysisJob queuedJob = insertJob(queuedRec.getId(), JobStatus.QUEUED, JobStage.TRANSCODING, null, 0);

        AnalysisDispatcher poolDispatcher = mock(AnalysisDispatcher.class);
        AnalysisRecoveryRunner runner = new AnalysisRecoveryRunner(
                store, poolDispatcher, InMemoryPipelineStore.newTransactionManager());

        runner.recoverIncompleteJobs();

        assertThat(store.findJobById(queuedJob.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(queuedRec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        verify(mqDispatcher, never()).sendAsync(any(), any(), any(), anyBoolean());
    }

    private InterviewRecord saveInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("RunnerCo");
        record.setPosition("Java");
        record.setRoundName("二面");
        record.setAnalysisStatus(status);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(
            Long interviewId,
            JobStatus status,
            JobStage stage,
            LocalDateTime leaseExpireAt,
            int version) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(status);
        job.setCurrentStage(stage);
        job.setLeaseExpireAt(leaseExpireAt);
        job.setExecutionVersion(version);
        job.setRecoveryCount(0);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        store.insertJob(job);
        return job;
    }
}
