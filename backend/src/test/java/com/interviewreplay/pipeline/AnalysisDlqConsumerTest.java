package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnalysisDlqConsumerTest {

    private InMemoryPipelineStore store;
    private AnalysisDlqConsumer dlqConsumer;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        dlqConsumer = new AnalysisDlqConsumer(store, InMemoryPipelineStore.newTransactionManager());
    }

    @Test
    void marksLatestNonTerminalJobAndInterviewFailed() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING);
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.TRANSCODING);

        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
    }

    @Test
    void staleDeadLetterNeverOverwritesNewerJobOrCompletedInterview() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACTING);
        AnalysisJob oldJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED, JobStage.TRANSCODING);
        AnalysisJob newerJob = insertJob(record.getId(), JobType.EXTRACT_QA, JobStatus.RUNNING, JobStage.EXTRACTING);

        // Delayed DLQ for oldJob arrives while newerJob is active.
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(oldJob.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(store.findJobById(oldJob.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findJobById(newerJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACTING);

        // Now interview completes; delayed DLQ for newerJob must also NOT overwrite COMPLETED.
        record.setAnalysisStatus(AnalysisStatus.COMPLETED);
        newerJob.setStatus(JobStatus.SUCCEEDED);
        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(newerJob.getId(), record.getId(), JobType.EXTRACT_QA, false));

        assertThat(store.findJobById(newerJob.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
    }

    @Test
    void cancelsJobWhenInterviewDeleted() {
        InterviewRecord record = saveInterview(AnalysisStatus.EXTRACTING);
        AnalysisJob job = insertJob(record.getId(), JobType.EXTRACT_QA, JobStatus.QUEUED, JobStage.EXTRACTING);
        record.setDeleted(true);

        dlqConsumer.handleDeadLetter(new AnalysisJobMessage(job.getId(), record.getId(), JobType.EXTRACT_QA, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    private InterviewRecord saveInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("DlqCo");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(Long interviewId, JobType type, JobStatus status, JobStage stage) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(status);
        job.setCurrentStage(stage);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }
}
