package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.entity.AnalysisJob;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JobLeaseHeartbeatManagerTest {

    private InMemoryPipelineStore store;
    private JobLeaseHeartbeatManager heartbeatManager;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        AnalysisRecoveryProperties props = new AnalysisRecoveryProperties();
        props.setLeaseEnabled(true);
        props.setLeaseDurationSeconds(300L);
        heartbeatManager = new JobLeaseHeartbeatManager(store, props, false);
    }

    @Test
    void renewsLeaseForMatchingVersionAndAutoUnregistersWhenOwnershipLost() {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(1L);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(JobStatus.QUEUED);
        job.setCurrentStage(JobStage.TRANSCODING);
        store.insertJob(job);

        LocalDateTime t0 = LocalDateTime.of(2026, 12, 8, 9, 0, 0);
        Integer v1 = store.claimQueuedJobWithLease(job.getId(), JobStage.TRANSCODING, t0, t0.plusSeconds(300));
        heartbeatManager.register(job.getId(), v1);

        LocalDateTime t1 = t0.plusSeconds(60);
        assertThat(heartbeatManager.renewActiveLeases(t1)).isEqualTo(1);
        assertThat(store.findJobById(job.getId()).getLeaseExpireAt()).isEqualTo(t1.plusSeconds(300));
        assertThat(heartbeatManager.isRegistered(job.getId(), v1)).isTrue();

        // Simulate LeaseReaper incrementing execution_version
        store.findJobById(job.getId()).setExecutionVersion(v1 + 1);
        LocalDateTime t2 = t1.plusSeconds(60);
        assertThat(heartbeatManager.renewActiveLeases(t2)).isZero();
        assertThat(heartbeatManager.isRegistered(job.getId(), v1)).isFalse();
        assertThat(heartbeatManager.activeCount()).isZero();
    }

    @Test
    void unregisterWithOldVersionDoesNotRemoveNewVersionRegistration() {
        heartbeatManager.register(100L, 1);
        heartbeatManager.register(100L, 2);

        heartbeatManager.unregister(100L, 1);
        assertThat(heartbeatManager.isRegistered(100L, 2)).isTrue();

        heartbeatManager.unregister(100L, 2);
        assertThat(heartbeatManager.activeCount()).isZero();
    }
}
