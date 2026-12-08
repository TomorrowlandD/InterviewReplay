package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStatus;
import org.junit.jupiter.api.Test;

class PipelineStateMachineTest {

    @Test
    void allowsAllValidAnalysisStatusTransitions() {
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PENDING, AnalysisStatus.TRANSCODING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCODING, AnalysisStatus.TRANSCRIBING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCODING, AnalysisStatus.PROOFREADING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCODING, AnalysisStatus.READY_FOR_EXTRACT)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCODING, AnalysisStatus.TRANSCRIBE_FAILED)).isTrue();

        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCRIBING, AnalysisStatus.PROOFREADING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCRIBING, AnalysisStatus.TRANSCRIBE_FAILED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCRIBE_FAILED, AnalysisStatus.TRANSCODING)).isTrue();

        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PROOFREADING, AnalysisStatus.READY_FOR_EXTRACT)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PROOFREADING, AnalysisStatus.PROOFREAD_FAILED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PROOFREAD_FAILED, AnalysisStatus.PROOFREADING)).isTrue();

        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.READY_FOR_EXTRACT, AnalysisStatus.PROOFREADING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.READY_FOR_EXTRACT, AnalysisStatus.EXTRACTING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.EXTRACTING, AnalysisStatus.COMPLETED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.EXTRACTING, AnalysisStatus.EXTRACT_FAILED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.EXTRACT_FAILED, AnalysisStatus.EXTRACTING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.COMPLETED, AnalysisStatus.EXTRACTING)).isTrue();

        assertThatCode(() -> PipelineStateMachine.assertTransition(AnalysisStatus.PENDING, AnalysisStatus.TRANSCODING))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsIllegalAnalysisStatusJumpsAndNulls() {
        assertThat(PipelineStateMachine.canTransition(null, AnalysisStatus.TRANSCODING)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PENDING, null)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PENDING, AnalysisStatus.COMPLETED)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.PENDING, AnalysisStatus.EXTRACTING)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCRIBING, AnalysisStatus.COMPLETED)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.TRANSCRIBE_FAILED, AnalysisStatus.EXTRACTING)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.COMPLETED, AnalysisStatus.PENDING)).isFalse();
        assertThat(PipelineStateMachine.canTransition(AnalysisStatus.COMPLETED, AnalysisStatus.TRANSCODING)).isFalse();

        assertThatThrownBy(() -> PipelineStateMachine.assertTransition(AnalysisStatus.PENDING, AnalysisStatus.COMPLETED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PENDING -> COMPLETED");
    }

    @Test
    void enforcesJobStatusTransitionsAndTerminalImmutability() {
        assertThat(PipelineStateMachine.canTransition(JobStatus.QUEUED, JobStatus.RUNNING)).isTrue();
        assertThat(PipelineStateMachine.canTransition(JobStatus.QUEUED, JobStatus.CANCELLED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(JobStatus.QUEUED, JobStatus.FAILED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(JobStatus.QUEUED, JobStatus.SUCCEEDED)).isFalse();

        assertThat(PipelineStateMachine.canTransition(JobStatus.RUNNING, JobStatus.QUEUED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(JobStatus.RUNNING, JobStatus.SUCCEEDED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(JobStatus.RUNNING, JobStatus.FAILED)).isTrue();
        assertThat(PipelineStateMachine.canTransition(JobStatus.RUNNING, JobStatus.CANCELLED)).isTrue();

        for (JobStatus terminal : new JobStatus[] {JobStatus.SUCCEEDED, JobStatus.FAILED, JobStatus.CANCELLED}) {
            assertThat(PipelineStateMachine.isTerminal(terminal)).isTrue();
            for (JobStatus target : JobStatus.values()) {
                assertThat(PipelineStateMachine.canTransition(terminal, target)).isFalse();
            }
        }
        assertThat(PipelineStateMachine.isTerminal(JobStatus.QUEUED)).isFalse();
        assertThat(PipelineStateMachine.isTerminal(JobStatus.RUNNING)).isFalse();

        assertThatThrownBy(() -> PipelineStateMachine.assertTransition(JobStatus.SUCCEEDED, JobStatus.RUNNING))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SUCCEEDED -> RUNNING");
    }
}
