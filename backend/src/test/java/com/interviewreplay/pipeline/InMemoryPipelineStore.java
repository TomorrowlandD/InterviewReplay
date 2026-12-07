package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.llm.TranscriptPatch;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Thread-safe in-memory PipelineStore with real Spring TransactionSynchronizationManager support
 * so afterCommit callbacks, CAS guards, and deleted==0 checks are tested deterministically.
 */
final class InMemoryPipelineStore implements PipelineStore {

    private final AtomicLong interviewIdSeq = new AtomicLong(1);
    private final AtomicLong jobIdSeq = new AtomicLong(1);
    private final AtomicLong segmentIdSeq = new AtomicLong(1);
    private final AtomicLong qaIdSeq = new AtomicLong(1);

    private final Map<Long, InterviewRecord> interviews = new ConcurrentHashMap<>();
    private final Map<Long, AnalysisJob> jobs = new ConcurrentHashMap<>();
    private final Map<Long, List<TranscriptSegment>> segmentsByInterview = new ConcurrentHashMap<>();
    private final Map<Long, List<InterviewQa>> qasByInterview = new ConcurrentHashMap<>();

    synchronized InterviewRecord saveInterview(InterviewRecord record) {
        if (record.getId() == null) {
            record.setId(interviewIdSeq.getAndIncrement());
        }
        if (record.getDeleted() == null) {
            record.setDeleted(false);
        }
        if (record.getQaCount() == null) {
            record.setQaCount(0);
        }
        if (record.getTranscriptVersion() == null) {
            record.setTranscriptVersion(0);
        }
        if (record.getQaManuallyModified() == null) {
            record.setQaManuallyModified(false);
        }
        interviews.put(record.getId(), record);
        return record;
    }

    synchronized void markInterviewDeleted(Long interviewId) {
        InterviewRecord record = interviews.get(interviewId);
        if (record != null) {
            record.setDeleted(true);
            record.setDeletedAt(LocalDateTime.now());
        }
        for (AnalysisJob job : jobs.values()) {
            if (interviewId.equals(job.getInterviewId())
                    && (job.getStatus() == JobStatus.QUEUED || job.getStatus() == JobStatus.RUNNING)) {
                job.setStatus(JobStatus.CANCELLED);
                job.setFinishedAt(LocalDateTime.now());
            }
        }
    }

    synchronized void incrementTranscriptVersion(Long interviewId) {
        InterviewRecord record = interviews.get(interviewId);
        if (record != null) {
            int current = record.getTranscriptVersion() != null ? record.getTranscriptVersion() : 0;
            record.setTranscriptVersion(current + 1);
        }
    }

    synchronized void seedSegments(Long interviewId, List<TranscriptSegment> segments) {
        List<TranscriptSegment> copy = new ArrayList<>();
        for (TranscriptSegment seg : segments) {
            if (seg.getId() == null) {
                seg.setId(segmentIdSeq.getAndIncrement());
            }
            seg.setInterviewId(interviewId);
            copy.add(seg);
        }
        segmentsByInterview.put(interviewId, copy);
    }

    synchronized void seedQas(Long interviewId, List<InterviewQa> qas) {
        List<InterviewQa> copy = new ArrayList<>();
        for (InterviewQa qa : qas) {
            if (qa.getId() == null) {
                qa.setId(qaIdSeq.getAndIncrement());
            }
            qa.setInterviewId(interviewId);
            copy.add(qa);
        }
        qasByInterview.put(interviewId, copy);
    }

    synchronized List<InterviewQa> listQas(Long interviewId) {
        return new ArrayList<>(qasByInterview.getOrDefault(interviewId, List.of()));
    }

    @Override
    public synchronized InterviewRecord findActiveInterview(Long interviewId) {
        InterviewRecord record = interviews.get(interviewId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            return null;
        }
        return record;
    }

    @Override
    public synchronized InterviewRecord findInterviewById(Long interviewId) {
        return interviews.get(interviewId);
    }

    @Override
    public synchronized boolean isInterviewDeleted(Long interviewId) {
        InterviewRecord record = interviews.get(interviewId);
        return record == null || Boolean.TRUE.equals(record.getDeleted());
    }

    @Override
    public synchronized boolean casTransitionInterview(
            Long interviewId,
            AnalysisStatus expectedStatus,
            AnalysisStatus targetStatus,
            String lastErrorMessage,
            boolean clearLastError) {
        InterviewRecord record = interviews.get(interviewId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            return false;
        }
        if (record.getAnalysisStatus() != expectedStatus) {
            return false;
        }
        record.setAnalysisStatus(targetStatus);
        if (clearLastError) {
            record.setLastErrorMessage(null);
        } else if (lastErrorMessage != null) {
            record.setLastErrorMessage(lastErrorMessage);
        }
        return true;
    }

    @Override
    public synchronized boolean updateInterviewStatusIfNotDeleted(
            Long interviewId,
            AnalysisStatus targetStatus,
            String lastErrorMessage,
            boolean clearLastError) {
        InterviewRecord record = interviews.get(interviewId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            return false;
        }
        record.setAnalysisStatus(targetStatus);
        if (clearLastError) {
            record.setLastErrorMessage(null);
        } else if (lastErrorMessage != null) {
            record.setLastErrorMessage(lastErrorMessage);
        }
        return true;
    }

    @Override
    public synchronized boolean updateNormalizedAudioIfNotDeleted(
            Long interviewId,
            String normalizedAudioKey,
            Long audioDurationMs) {
        InterviewRecord record = interviews.get(interviewId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            return false;
        }
        record.setNormalizedAudioKey(normalizedAudioKey);
        if (audioDurationMs != null && audioDurationMs > 0) {
            record.setAudioDurationMs(audioDurationMs);
        }
        record.setAnalysisStatus(AnalysisStatus.TRANSCRIBING);
        record.setLastErrorMessage(null);
        return true;
    }

    @Override
    public synchronized void insertJob(AnalysisJob job) {
        if (job.getId() == null) {
            job.setId(jobIdSeq.getAndIncrement());
        }
        if (job.getCreatedAt() == null) {
            job.setCreatedAt(LocalDateTime.now());
        }
        if (job.getMqSendStatus() == null) {
            job.setMqSendStatus(MqSendStatus.SENT);
        }
        if (job.getMqSendRetryCount() == null) {
            job.setMqSendRetryCount(0);
        }
        jobs.put(job.getId(), job);
    }

    @Override
    public synchronized AnalysisJob findJobById(Long jobId) {
        return jobs.get(jobId);
    }

    @Override
    public synchronized AnalysisJob findLatestJob(Long interviewId) {
        return jobs.values().stream()
                .filter(j -> interviewId.equals(j.getInterviewId()))
                .max(Comparator.comparing(AnalysisJob::getId))
                .orElse(null);
    }

    @Override
    public synchronized List<AnalysisJob> findIncompleteJobs() {
        return jobs.values().stream()
                .filter(j -> j.getStatus() == JobStatus.QUEUED || j.getStatus() == JobStatus.RUNNING)
                .sorted(Comparator.comparing(AnalysisJob::getId))
                .toList();
    }

    @Override
    public synchronized boolean markJobRunning(Long jobId, JobStage stage, LocalDateTime startedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        job.setStatus(JobStatus.RUNNING);
        job.setCurrentStage(stage);
        if (startedAt != null) {
            job.setStartedAt(startedAt);
        }
        return true;
    }

    @Override
    public synchronized boolean claimQueuedJob(Long jobId, JobStage stage, LocalDateTime startedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || job.getStatus() != JobStatus.QUEUED) {
            return false;
        }
        job.setStatus(JobStatus.RUNNING);
        if (stage != null) {
            job.setCurrentStage(stage);
        }
        if (startedAt != null) {
            job.setStartedAt(startedAt);
        }
        return true;
    }

    @Override
    public synchronized boolean releaseRunningJobToQueued(Long jobId, String errorMessage) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || job.getStatus() != JobStatus.RUNNING) {
            return false;
        }
        job.setStatus(JobStatus.QUEUED);
        job.setErrorMessage(errorMessage);
        return true;
    }

    @Override
    public synchronized boolean markJobMqSent(Long jobId, String msgId, LocalDateTime sentAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || job.getMqSendStatus() != MqSendStatus.PENDING) {
            return false;
        }
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setMqMsgId(msgId);
        job.setMqLastSendAt(sentAt != null ? sentAt : LocalDateTime.now());
        return true;
    }

    @Override
    public synchronized boolean recordJobMqSendAttempt(Long jobId, LocalDateTime attemptedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null
                || job.getMqSendStatus() != MqSendStatus.PENDING
                || job.getStatus() != JobStatus.QUEUED) {
            return false;
        }
        int current = job.getMqSendRetryCount() != null ? job.getMqSendRetryCount() : 0;
        job.setMqSendRetryCount(current + 1);
        job.setMqLastSendAt(attemptedAt != null ? attemptedAt : LocalDateTime.now());
        return true;
    }

    @Override
    public synchronized boolean markJobMqSendFailed(Long jobId, String errorMessage, LocalDateTime failedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null
                || job.getMqSendStatus() != MqSendStatus.PENDING
                || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        LocalDateTime ts = failedAt != null ? failedAt : LocalDateTime.now();
        job.setMqSendStatus(MqSendStatus.FAILED);
        job.setMqLastSendAt(ts);
        job.setStatus(JobStatus.FAILED);
        job.setErrorMessage(errorMessage);
        job.setFinishedAt(ts);
        return true;
    }

    @Override
    public synchronized List<AnalysisJob> findPendingMqJobsCreatedBefore(LocalDateTime cutoff, int limit) {
        return jobs.values().stream()
                .filter(j -> j.getMqSendStatus() == MqSendStatus.PENDING
                        && j.getStatus() == JobStatus.QUEUED
                        && j.getCreatedAt() != null
                        && !j.getCreatedAt().isAfter(cutoff))
                .sorted(Comparator.comparing(AnalysisJob::getCreatedAt).thenComparing(AnalysisJob::getId))
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public synchronized boolean markInterviewFailedIfLatestJob(
            Long interviewId,
            Long jobId,
            AnalysisStatus failedStatus,
            String errorMessage) {
        AnalysisJob latest = findLatestJob(interviewId);
        if (latest == null || !jobId.equals(latest.getId())) {
            return false;
        }
        InterviewRecord record = interviews.get(interviewId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            return false;
        }
        AnalysisStatus current = record.getAnalysisStatus();
        if (current != AnalysisStatus.TRANSCODING
                && current != AnalysisStatus.TRANSCRIBING
                && current != AnalysisStatus.PROOFREADING
                && current != AnalysisStatus.EXTRACTING) {
            return false;
        }
        record.setAnalysisStatus(failedStatus);
        record.setLastErrorMessage(errorMessage);
        return true;
    }

    @Override
    public synchronized boolean updateJobStage(Long jobId, JobStage stage) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        job.setCurrentStage(stage);
        return true;
    }

    @Override
    public synchronized boolean updateJobExternalTaskId(Long jobId, String externalTaskId) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        job.setExternalTaskId(externalTaskId);
        return true;
    }

    @Override
    public synchronized boolean markJobSucceeded(
            Long jobId,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        job.setStatus(JobStatus.SUCCEEDED);
        job.setErrorMessage(null);
        if (promptTokens != null) {
            job.setPromptTokens(promptTokens);
        }
        if (completionTokens != null) {
            job.setCompletionTokens(completionTokens);
        }
        job.setFinishedAt(finishedAt);
        return true;
    }

    @Override
    public synchronized boolean markJobFailed(Long jobId, String errorMessage, LocalDateTime finishedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        job.setStatus(JobStatus.FAILED);
        job.setErrorMessage(errorMessage);
        job.setFinishedAt(finishedAt);
        return true;
    }

    @Override
    public synchronized boolean markJobCancelled(Long jobId, LocalDateTime finishedAt) {
        AnalysisJob job = jobs.get(jobId);
        if (job == null || (job.getStatus() != JobStatus.QUEUED && job.getStatus() != JobStatus.RUNNING)) {
            return false;
        }
        job.setStatus(JobStatus.CANCELLED);
        job.setFinishedAt(finishedAt);
        return true;
    }

    @Override
    public synchronized List<TranscriptSegment> listTranscriptSegments(Long interviewId) {
        return segmentsByInterview.getOrDefault(interviewId, List.of()).stream()
                .sorted(Comparator.comparing(TranscriptSegment::getSeqId))
                .toList();
    }

    @Override
    public synchronized InterviewRecord findLatestReusableSource(
            Long userId,
            String audioMd5,
            Long audioFileSize,
            Long excludeInterviewId) {
        if (userId == null
                || audioMd5 == null
                || audioMd5.isBlank()
                || audioFileSize == null
                || audioFileSize <= 0) {
            return null;
        }
        return interviews.values().stream()
                .filter(r -> !Boolean.TRUE.equals(r.getDeleted()))
                .filter(r -> userId.equals(r.getUserId()))
                .filter(r -> audioMd5.equals(r.getAudioMd5()))
                .filter(r -> audioFileSize.equals(r.getAudioFileSize()))
                .filter(r -> excludeInterviewId == null || !excludeInterviewId.equals(r.getId()))
                .filter(r -> r.getAnalysisStatus() == AnalysisStatus.READY_FOR_EXTRACT
                        || r.getAnalysisStatus() == AnalysisStatus.EXTRACTING
                        || r.getAnalysisStatus() == AnalysisStatus.COMPLETED
                        || r.getAnalysisStatus() == AnalysisStatus.EXTRACT_FAILED)
                .filter(r -> r.getNormalizedAudioKey() != null && !r.getNormalizedAudioKey().isBlank())
                .max(Comparator.comparing(InterviewRecord::getId))
                .orElse(null);
    }

    @Override
    public synchronized boolean saveReusedTranscriptAndCompleteIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments,
            LocalDateTime finishedAt) {
        InterviewRecord record = interviews.get(interviewId);
        AnalysisJob job = jobs.get(jobId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())
                || job == null || job.getStatus() == JobStatus.CANCELLED) {
            return false;
        }
        record.setNormalizedAudioKey(normalizedAudioKey);
        if (audioDurationMs != null && audioDurationMs > 0) {
            record.setAudioDurationMs(audioDurationMs);
        }
        record.setTranscriptVersion(1);
        record.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        record.setLastErrorMessage(null);
        seedSegments(interviewId, segments);
        return markJobSucceeded(jobId, 0, 0, finishedAt);
    }

    @Override
    public synchronized boolean saveReusedRawTranscriptForProofreadIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments) {
        InterviewRecord record = interviews.get(interviewId);
        AnalysisJob job = jobs.get(jobId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())
                || job == null || job.getStatus() == JobStatus.CANCELLED) {
            return false;
        }
        record.setNormalizedAudioKey(normalizedAudioKey);
        if (audioDurationMs != null && audioDurationMs > 0) {
            record.setAudioDurationMs(audioDurationMs);
        }
        record.setTranscriptVersion(1);
        record.setAnalysisStatus(AnalysisStatus.PROOFREADING);
        record.setLastErrorMessage(null);
        seedSegments(interviewId, segments);
        job.setCurrentStage(JobStage.PROOFREADING);
        return true;
    }

    @Override
    public synchronized boolean saveTranscriptSegmentsIfNotDeleted(
            Long interviewId,
            Long jobId,
            List<TranscriptSegment> segments) {
        InterviewRecord record = interviews.get(interviewId);
        AnalysisJob job = jobs.get(jobId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())
                || job == null || job.getStatus() == JobStatus.CANCELLED) {
            return false;
        }
        record.setTranscriptVersion(1);
        record.setAnalysisStatus(AnalysisStatus.PROOFREADING);
        record.setLastErrorMessage(null);
        seedSegments(interviewId, segments);
        job.setCurrentStage(JobStage.PROOFREADING);
        return true;
    }

    @Override
    public synchronized boolean applyProofreadPatchesIfNotDeleted(
            Long interviewId,
            Long jobId,
            List<TranscriptPatch> patches,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        InterviewRecord record = interviews.get(interviewId);
        AnalysisJob job = jobs.get(jobId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())
                || job == null || job.getStatus() == JobStatus.CANCELLED) {
            return false;
        }
        record.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        record.setLastErrorMessage(null);
        List<TranscriptSegment> segments = segmentsByInterview.getOrDefault(interviewId, List.of());
        if (patches != null) {
            for (TranscriptPatch patch : patches) {
                for (TranscriptSegment seg : segments) {
                    if (seg.getSeqId().equals(patch.seqId()) && seg.getEditSource() != EditSource.MANUAL) {
                        if (patch.speakerId() != null && !patch.speakerId().isBlank()) {
                            seg.setSpeakerId(patch.speakerId().trim());
                        }
                        if (patch.editedText() != null && !patch.editedText().isBlank()) {
                            seg.setEditedText(patch.editedText());
                        }
                        seg.setEditSource(EditSource.AI);
                    }
                }
            }
        }
        return markJobSucceeded(jobId, promptTokens, completionTokens, finishedAt);
    }

    @Override
    public synchronized boolean atomicallyReplaceQasIfNotDeleted(
            Long interviewId,
            Long jobId,
            int inputTranscriptVersion,
            List<InterviewQa> newQas,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        InterviewRecord record = interviews.get(interviewId);
        AnalysisJob job = jobs.get(jobId);
        if (record == null || Boolean.TRUE.equals(record.getDeleted())
                || job == null || job.getStatus() == JobStatus.CANCELLED) {
            return false;
        }
        record.setAnalysisStatus(AnalysisStatus.COMPLETED);
        record.setLastErrorMessage(null);
        record.setQaCount(newQas.size());
        record.setQaSourceVersion(inputTranscriptVersion);
        record.setQaManuallyModified(false);
        seedQas(interviewId, newQas);
        return markJobSucceeded(jobId, promptTokens, completionTokens, finishedAt);
    }

    static AbstractPlatformTransactionManager newTransactionManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
                // no-op for in-memory store
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                // Spring invokes registered TransactionSynchronization.afterCommit() right after this.
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
                // no-op
            }
        };
    }
}
