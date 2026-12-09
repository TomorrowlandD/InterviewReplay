package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.integration.llm.TranscriptPatch;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Persistence boundary for the analysis pipeline.
 * Encapsulates CAS state transitions, deleted==0 write guards, and atomic replacements.
 */
public interface PipelineStore {

    InterviewRecord findActiveInterview(Long interviewId);

    InterviewRecord findInterviewById(Long interviewId);

    boolean isInterviewDeleted(Long interviewId);

    boolean casTransitionInterview(
            Long interviewId,
            AnalysisStatus expectedStatus,
            AnalysisStatus targetStatus,
            String lastErrorMessage,
            boolean clearLastError);

    boolean updateInterviewStatusIfNotDeleted(
            Long interviewId,
            AnalysisStatus targetStatus,
            String lastErrorMessage,
            boolean clearLastError);

    boolean updateNormalizedAudioIfNotDeleted(
            Long interviewId,
            String normalizedAudioKey,
            Long audioDurationMs);

    boolean updateNormalizedAudioIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            String normalizedAudioKey,
            Long audioDurationMs);

    boolean clearNormalizedAudioKeyIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion);

    boolean advanceToProofreadingIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion);

    void insertJob(AnalysisJob job);

    AnalysisJob findJobById(Long jobId);

    AnalysisJob findLatestJob(Long interviewId);

    List<AnalysisJob> findIncompleteJobs();

    boolean markJobRunning(Long jobId, JobStage stage, LocalDateTime startedAt);

    boolean claimQueuedJob(Long jobId, JobStage stage, LocalDateTime startedAt);

    Integer claimQueuedJobWithLease(Long jobId, JobStage stage, LocalDateTime startedAt, LocalDateTime leaseExpireAt);

    boolean renewJobLease(Long jobId, int expectedVersion, LocalDateTime newLeaseExpireAt);

    List<AnalysisJob> findExpiredRunningJobs(LocalDateTime cutoff, int limit);

    boolean reclaimExpiredRunningJob(
            Long jobId,
            int expectedVersion,
            LocalDateTime cutoff,
            LocalDateTime reclaimedAt);

    boolean markExpiredJobRecoveryExhausted(
            Long jobId,
            int expectedVersion,
            LocalDateTime cutoff,
            String errorMessage,
            LocalDateTime finishedAt);

    boolean releaseRunningJobToQueued(Long jobId, String errorMessage);

    boolean releaseRunningJobToQueued(Long jobId, Integer expectedVersion, String errorMessage);

    boolean markJobMqSent(Long jobId, String msgId, LocalDateTime sentAt);

    boolean recordJobMqSendAttempt(Long jobId, LocalDateTime attemptedAt);

    boolean markJobMqSendFailed(Long jobId, String errorMessage, LocalDateTime failedAt);

    List<AnalysisJob> findPendingMqJobsCreatedBefore(LocalDateTime cutoff, int limit);

    boolean markInterviewFailedIfLatestJob(
            Long interviewId,
            Long jobId,
            AnalysisStatus failedStatus,
            String errorMessage);

    boolean updateJobStage(Long jobId, JobStage stage);

    boolean updateJobStage(Long jobId, Integer expectedVersion, JobStage stage);

    boolean updateJobExternalTaskId(Long jobId, String externalTaskId);

    boolean updateJobExternalTaskId(Long jobId, Integer expectedVersion, String externalTaskId);

    boolean markJobSucceeded(Long jobId, Integer promptTokens, Integer completionTokens, LocalDateTime finishedAt);

    boolean markJobSucceeded(
            Long jobId,
            Integer expectedVersion,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt);

    boolean markJobFailed(Long jobId, String errorMessage, LocalDateTime finishedAt);

    boolean markJobFailed(Long jobId, Integer expectedVersion, String errorMessage, LocalDateTime finishedAt);

    boolean markJobCancelled(Long jobId, LocalDateTime finishedAt);

    List<TranscriptSegment> listTranscriptSegments(Long interviewId);

    /**
     * Finds the latest non-deleted interview belonging to the same user with matching audio fingerprint
     * whose Stage 1 artifacts (normalized audio + transcript) are complete and eligible for reuse.
     */
    InterviewRecord findLatestReusableSource(
            Long userId,
            String audioMd5,
            Long audioFileSize,
            Long excludeInterviewId);

    /**
     * Finds up to {@code limit} latest non-deleted interviews belonging to the same user with matching
     * audio fingerprint that have a non-blank {@code normalized_audio_key}, ordered by {@code id DESC}.
     */
    List<InterviewRecord> findReusableSources(
            Long userId,
            String audioMd5,
            Long audioFileSize,
            Long excludeInterviewId,
            int limit);

    /**
     * Atomically binds copied normalized audio, saves deep-copied transcript segments, initializes
     * transcript_version = 1, transitions interview to READY_FOR_EXTRACT, and marks job SUCCEEDED
     * if interview is not deleted and job is not cancelled.
     */
    boolean saveReusedTranscriptAndCompleteIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments,
            LocalDateTime finishedAt);

    boolean saveReusedTranscriptAndCompleteIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments,
            LocalDateTime finishedAt);

    /**
     * Atomically binds copied normalized audio, saves restored RAW transcript segments, initializes
     * transcript_version = 1, transitions interview to PROOFREADING, and advances job stage to
     * PROOFREADING if interview is not deleted and job is not cancelled.
     */
    boolean saveReusedRawTranscriptForProofreadIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments);

    boolean saveReusedRawTranscriptForProofreadIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments);

    /**
     * Atomically replaces transcript segments, initializes transcript_version = 1,
     * and transitions interview status to PROOFREADING if interview is not deleted.
     *
     * @return true if committed; false if interview was deleted or job cancelled.
     */
    boolean saveTranscriptSegmentsIfNotDeleted(
            Long interviewId,
            Long jobId,
            List<TranscriptSegment> segments);

    boolean saveTranscriptSegmentsIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            List<TranscriptSegment> segments);

    /**
     * Atomically applies AI proofread patches (skipping MANUAL segments), transitions interview
     * to READY_FOR_EXTRACT, and marks job SUCCEEDED if interview is not deleted.
     *
     * @return true if committed; false if interview was deleted or job cancelled.
     */
    boolean applyProofreadPatchesIfNotDeleted(
            Long interviewId,
            Long jobId,
            List<TranscriptPatch> patches,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt);

    boolean applyProofreadPatchesIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            List<TranscriptPatch> patches,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt);

    /**
     * Atomically replaces all interview_qa rows for the interview, updates qa_count,
     * qa_source_version, qa_manually_modified = false, analysis_status = COMPLETED,
     * and marks job SUCCEEDED if interview is not deleted.
     *
     * @return true if committed; false if interview was deleted or job cancelled.
     */
    boolean atomicallyReplaceQasIfNotDeleted(
            Long interviewId,
            Long jobId,
            int inputTranscriptVersion,
            List<InterviewQa> newQas,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt);

    boolean atomicallyReplaceQasIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            int inputTranscriptVersion,
            List<InterviewQa> newQas,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt);

    /**
     * Finds the smart summary row for the interview, or null if never initialized.
     */
    default InterviewSummary findSummaryByInterviewId(Long interviewId) {
        return null;
    }

    /**
     * Idempotently ensures the interview_summary row exists (intended to run in autocommit / outside
     * the FOR UPDATE transaction to avoid InnoDB INSERT IGNORE S-lock -> X-lock upgrade deadlocks).
     */
    default void ensureSummaryRowExists(Long interviewId) {
        // no-op by default for in-memory stores
    }

    /**
     * Locks the interview_summary row FOR UPDATE within the caller's active transaction
     * (creating it first if absent).
     */
    default InterviewSummary lockOrInitSummary(Long interviewId) {
        throw new UnsupportedOperationException("lockOrInitSummary not implemented");
    }

    /**
     * Transitions interview_summary to GENERATING and binds active_job_id while keeping any
     * existing content_json, source_transcript_version, and manually_modified intact.
     */
    default boolean beginSummaryGeneration(Long interviewId, Long jobId) {
        throw new UnsupportedOperationException("beginSummaryGeneration not implemented");
    }

    /**
     * Atomically replaces interview_summary content and marks the GENERATE_SUMMARY job SUCCEEDED
     * only if the interview is not deleted, job ownership matches, active_job_id == jobId,
     * and summary_version == baseSummaryVersion.
     */
    default boolean atomicallyReplaceSummaryIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedJobVersion,
            int baseSummaryVersion,
            int inputTranscriptVersion,
            String promptVersion,
            SummaryContent content,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        throw new UnsupportedOperationException("atomicallyReplaceSummaryIfNotDeleted not implemented");
    }

    /**
     * Marks interview_summary FAILED and clears active_job_id ONLY if active_job_id == jobId.
     * Existing content_json, source_transcript_version, and manually_modified remain untouched.
     */
    default boolean markSummaryFailedIfActiveJob(Long interviewId, Long jobId, String errorMessage) {
        return false;
    }

    /**
     * Aborts an in-flight summary generation (e.g. transcript changed before or during LLM run)
     * by restoring status (READY if old content exists, NOT_GENERATED otherwise) and clearing
     * active_job_id ONLY if active_job_id == jobId.
     */
    default boolean abortSummaryGenerationIfActiveJob(
            Long interviewId,
            Long jobId,
            SummaryStatus restoreStatus) {
        return false;
    }

    /**
     * Updates interview_summary after manual editing or follow-up item deletion with optimistic
     * lock check on summary_version and guard against status == GENERATING.
     */
    default boolean updateSummaryManualEdit(
            Long interviewId,
            int expectedSummaryVersion,
            SummaryContent updatedContent) {
        throw new UnsupportedOperationException("updateSummaryManualEdit not implemented");
    }
}
