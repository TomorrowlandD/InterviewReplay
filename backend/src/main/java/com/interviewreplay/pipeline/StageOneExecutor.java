package com.interviewreplay.pipeline;

import com.aliyun.oss.OSSException;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.service.TranscriptService;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.llm.TranscriptPatch;
import com.interviewreplay.integration.llm.TranscriptPromptLine;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stage 1 async executor:
 * Transcode (FFmpeg) -> ASR (Paraformer-v2 submit + poll) -> AI Incremental Proofread (DeepSeek).
 * Stops at READY_FOR_EXTRACT for user review.
 */
@Component
public class StageOneExecutor {

    private static final Logger log = LoggerFactory.getLogger(StageOneExecutor.class);
    private static final Duration DEFAULT_ASR_URL_TTL = Duration.ofMinutes(60);
    private static final long DEFAULT_POLL_INTERVAL_MS = 3000L;
    private static final int DEFAULT_MAX_POLL_ATTEMPTS = 600;
    private static final int MAX_ERROR_LENGTH = 1024;
    private static final int DEDUP_CANDIDATE_LIMIT = 20;

    private final PipelineStore store;
    private final AudioStorageService audioStorageService;
    private final AudioPreprocessor audioPreprocessor;
    private final AsrClient asrClient;
    private final LlmClient llmClient;
    private final OssProperties ossProperties;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;
    private final ContentDedupLockService dedupLockService;
    private final JobLeaseHeartbeatManager heartbeatManager;

    private volatile long asrPollIntervalMs = DEFAULT_POLL_INTERVAL_MS;
    private volatile int asrMaxPollAttempts = DEFAULT_MAX_POLL_ATTEMPTS;

    public StageOneExecutor(
            PipelineStore store,
            AudioStorageService audioStorageService,
            AudioPreprocessor audioPreprocessor,
            AsrClient asrClient,
            LlmClient llmClient,
            OssProperties ossProperties,
            PlatformTransactionManager transactionManager) {
        this(
                store,
                audioStorageService,
                audioPreprocessor,
                asrClient,
                llmClient,
                ossProperties,
                transactionManager,
                new NoopContentDedupLockService(),
                null);
    }

    public StageOneExecutor(
            PipelineStore store,
            AudioStorageService audioStorageService,
            AudioPreprocessor audioPreprocessor,
            AsrClient asrClient,
            LlmClient llmClient,
            OssProperties ossProperties,
            PlatformTransactionManager transactionManager,
            ContentDedupLockService dedupLockService) {
        this(
                store,
                audioStorageService,
                audioPreprocessor,
                asrClient,
                llmClient,
                ossProperties,
                transactionManager,
                dedupLockService,
                null);
    }

    @Autowired
    public StageOneExecutor(
            PipelineStore store,
            AudioStorageService audioStorageService,
            AudioPreprocessor audioPreprocessor,
            AsrClient asrClient,
            LlmClient llmClient,
            OssProperties ossProperties,
            PlatformTransactionManager transactionManager,
            ContentDedupLockService dedupLockService,
            JobLeaseHeartbeatManager heartbeatManager) {
        this.store = store;
        this.audioStorageService = audioStorageService;
        this.audioPreprocessor = audioPreprocessor;
        this.asrClient = asrClient;
        this.llmClient = llmClient;
        this.ossProperties = ossProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate.setReadOnly(true);
        this.dedupLockService = dedupLockService != null ? dedupLockService : new NoopContentDedupLockService();
        this.heartbeatManager = heartbeatManager;
    }

    void setAsrPollingConfig(long pollIntervalMs, int maxPollAttempts) {
        this.asrPollIntervalMs = Math.max(0L, pollIntervalMs);
        this.asrMaxPollAttempts = Math.max(1, maxPollAttempts);
    }

    public void executeTranscribeAndProofread(Long jobId) {
        executeTranscribeAndProofread(jobId, false, null);
    }

    public void executeTranscribeAndProofread(Long jobId, boolean rethrowRetryable) {
        executeTranscribeAndProofread(jobId, rethrowRetryable, null);
    }

    public void executeTranscribeAndProofread(Long jobId, boolean rethrowRetryable, Integer expectedVersion) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }

        JobStage activeStage = JobStage.TRANSCODING;
        ContentDedupLockService.LockHandle lockHandle = ContentDedupLockService.LockHandle.disabled();
        registerHeartbeat(jobId, expectedVersion);
        try {
            // Checkpoint 2 (backward scan): RAW/edited transcript already persisted -> skip transcode & ASR.
            if (isCheckpoint2Ready(interviewId)) {
                if (expectedVersion == null) {
                    boolean started = store.markJobRunning(jobId, JobStage.PROOFREADING, LocalDateTime.now());
                    if (!started || shouldAbort(interviewId, jobId, null)) {
                        return;
                    }
                }
                activeStage = JobStage.PROOFREADING;
                boolean advanced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    boolean ok = store.advanceToProofreadingIfNotDeleted(interviewId, jobId, expectedVersion);
                    if (!ok) {
                        status.setRollbackOnly();
                    }
                    return ok;
                }));
                if (!advanced) {
                    cancelOnlyIfInterviewDeleted(interviewId, jobId);
                    return;
                }
                log.info("Checkpoint 2 hit (transcript already persisted): interviewId={}, jobId={}, skipping transcode & ASR",
                        interviewId, jobId);
                runProofreadStage(interviewId, jobId, expectedVersion);
                return;
            }

            InterviewRecord target = store.findActiveInterview(interviewId);
            if (target == null) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }

            boolean hasNormalizedKey = target.getNormalizedAudioKey() != null && !target.getNormalizedAudioKey().isBlank();
            if (!hasNormalizedKey && dedupLockService.isEnabled() && hasValidFingerprint(target)) {
                lockHandle = dedupLockService.tryAcquire(
                        target.getUserId(), target.getAudioMd5(), target.getAudioFileSize());
                if (lockHandle.isBusy()) {
                    throw new ContentDedupLockBusyException("同内容录音正在解析中，请稍后重试");
                }
            }

            // 1. Mark job running (thread-pool mode) or verify lease ownership (MQ mode)
            if (expectedVersion == null) {
                boolean started = store.markJobRunning(jobId, JobStage.TRANSCODING, LocalDateTime.now());
                if (!started || shouldAbort(interviewId, jobId, null)) {
                    return;
                }
            } else if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return;
            }

            // 1b. Content-level deduplication reuse (only when lock acquired; degraded falls back cleanly)
            String normalizedKey = null;
            if (lockHandle.isAcquired()) {
                ReuseResult reuseResult = tryReuseFromHistory(target, jobId, expectedVersion);
                if (reuseResult.outcome() == ReuseOutcome.COMPLETED_DIRECTLY
                        || reuseResult.outcome() == ReuseOutcome.CANCELLED) {
                    return;
                }
                if (reuseResult.outcome() == ReuseOutcome.NEEDS_PROOFREAD) {
                    activeStage = JobStage.PROOFREADING;
                    runProofreadStage(interviewId, jobId, expectedVersion);
                    return;
                }
                if (reuseResult.outcome() == ReuseOutcome.NEEDS_ASR) {
                    normalizedKey = reuseResult.normalizedKey();
                }
            }

            // 2. Checkpoint 1 + Normal Transcoding (skipped when Tier 3 dedup already reused normalized audio)
            if (normalizedKey == null) {
                normalizedKey = runTranscodeStage(interviewId, jobId, expectedVersion);
                if (normalizedKey == null) {
                    return; // cancelled due to deletion or lost execution ownership
                }
            }

            // 3. ASR Transcription (submit + poll + persist segments)
            activeStage = JobStage.TRANSCRIBING;
            boolean transcriptSaved = runTranscribeStage(
                    interviewId, jobId, expectedVersion, normalizedKey, job.getExternalTaskId());
            if (!transcriptSaved) {
                return; // cancelled due to deletion or lost execution ownership
            }

            // 4. AI Incremental Proofreading
            activeStage = JobStage.PROOFREADING;
            runProofreadStage(interviewId, jobId, expectedVersion);
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                throw wrapRetryable(ex);
            }
            handleFailure(interviewId, jobId, expectedVersion, activeStage, ex);
        } finally {
            unregisterHeartbeat(jobId, expectedVersion);
            dedupLockService.releaseSafely(lockHandle);
        }
    }

    private boolean isCheckpoint2Ready(Long interviewId) {
        return Boolean.TRUE.equals(readOnlyTransactionTemplate.execute(status -> {
            InterviewRecord record = store.findActiveInterview(interviewId);
            if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
                return false;
            }
            if (record.getTranscriptVersion() == null || record.getTranscriptVersion() < 1) {
                return false;
            }
            if (record.getNormalizedAudioKey() == null || record.getNormalizedAudioKey().isBlank()) {
                return false;
            }
            List<TranscriptSegment> segments = store.listTranscriptSegments(interviewId);
            return segments != null && !segments.isEmpty();
        }));
    }

    private enum ReuseOutcome {
        FALLBACK,
        COMPLETED_DIRECTLY,
        NEEDS_PROOFREAD,
        NEEDS_ASR,
        CANCELLED
    }

    private enum ReuseTier {
        FULL,
        RAW_FOR_PROOFREAD,
        AUDIO_ONLY
    }

    private record ReuseResult(ReuseOutcome outcome, String normalizedKey) {
        static ReuseResult of(ReuseOutcome outcome) {
            return new ReuseResult(outcome, null);
        }
    }

    private record SourceSnapshot(ReuseTier tier, InterviewRecord source, List<TranscriptSegment> segments) {
    }

    private ReuseResult tryReuseFromHistory(InterviewRecord target, Long jobId, Integer expectedVersion) {
        Long targetInterviewId = target.getId();
        SourceSnapshot snapshot = readOnlyTransactionTemplate.execute(status -> {
            List<InterviewRecord> candidates = store.findReusableSources(
                    target.getUserId(),
                    target.getAudioMd5(),
                    target.getAudioFileSize(),
                    targetInterviewId,
                    DEDUP_CANDIDATE_LIMIT);
            if (candidates == null || candidates.isEmpty()) {
                return null;
            }
            return selectBestReusableCandidate(target, candidates);
        });
        if (snapshot == null) {
            return ReuseResult.of(ReuseOutcome.FALLBACK);
        }
        if (shouldAbort(targetInterviewId, jobId, expectedVersion)) {
            return ReuseResult.of(ReuseOutcome.CANCELLED);
        }

        InterviewRecord source = snapshot.source();
        List<TranscriptSegment> sourceSegments = snapshot.segments();
        String newNormalizedKey = "interviews/" + targetInterviewId + "/normalized/" + UUID.randomUUID() + ".mp3";
        try {
            audioStorageService.copyObject(source.getNormalizedAudioKey(), newNormalizedKey);
        } catch (OSSException ex) {
            if ("NoSuchKey".equals(ex.getErrorCode())) {
                log.warn("Dedup source OSS object missing (NoSuchKey): sourceInterviewId={}, key={}, falling back",
                        source.getId(), source.getNormalizedAudioKey());
                return ReuseResult.of(ReuseOutcome.FALLBACK);
            }
            throw ex;
        }

        boolean normalizedKeyCommitted = false;
        try {
            if (snapshot.tier() == ReuseTier.FULL) {
                List<TranscriptSegment> copied = deepCopySegments(sourceSegments, targetInterviewId, false);
                boolean saved = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    boolean ok = store.saveReusedTranscriptAndCompleteIfNotDeleted(
                            targetInterviewId,
                            jobId,
                            expectedVersion,
                            newNormalizedKey,
                            source.getAudioDurationMs(),
                            copied,
                            LocalDateTime.now());
                    if (!ok) {
                        status.setRollbackOnly();
                    }
                    return ok;
                }));
                if (!saved) {
                    bestEffortDeleteOssObject(newNormalizedKey);
                    cancelOnlyIfInterviewDeleted(targetInterviewId, jobId);
                    return ReuseResult.of(ReuseOutcome.CANCELLED);
                }
                normalizedKeyCommitted = true;
                log.info("Content dedup hit (Tier 1 full reuse): targetInterviewId={}, sourceInterviewId={}, jobId={}",
                        targetInterviewId, source.getId(), jobId);
                return ReuseResult.of(ReuseOutcome.COMPLETED_DIRECTLY);
            } else if (snapshot.tier() == ReuseTier.RAW_FOR_PROOFREAD) {
                List<TranscriptSegment> restoredRaw = deepCopySegments(sourceSegments, targetInterviewId, true);
                boolean saved = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    boolean ok = store.saveReusedRawTranscriptForProofreadIfNotDeleted(
                            targetInterviewId,
                            jobId,
                            expectedVersion,
                            newNormalizedKey,
                            source.getAudioDurationMs(),
                            restoredRaw);
                    if (!ok) {
                        status.setRollbackOnly();
                    }
                    return ok;
                }));
                if (!saved) {
                    bestEffortDeleteOssObject(newNormalizedKey);
                    cancelOnlyIfInterviewDeleted(targetInterviewId, jobId);
                    return ReuseResult.of(ReuseOutcome.CANCELLED);
                }
                normalizedKeyCommitted = true;
                log.info("Content dedup hit (Tier 2 raw restore for LLM proofread): targetInterviewId={}, sourceInterviewId={}, jobId={}",
                        targetInterviewId, source.getId(), jobId);
                return ReuseResult.of(ReuseOutcome.NEEDS_PROOFREAD);
            } else {
                boolean saved = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    boolean ok = store.updateNormalizedAudioIfNotDeleted(
                            targetInterviewId,
                            jobId,
                            expectedVersion,
                            newNormalizedKey,
                            source.getAudioDurationMs());
                    if (!ok) {
                        status.setRollbackOnly();
                    }
                    return ok;
                }));
                if (!saved) {
                    bestEffortDeleteOssObject(newNormalizedKey);
                    cancelOnlyIfInterviewDeleted(targetInterviewId, jobId);
                    return ReuseResult.of(ReuseOutcome.CANCELLED);
                }
                normalizedKeyCommitted = true;
                log.info("Content dedup hit (Tier 3 normalized audio reuse for ASR): targetInterviewId={}, sourceInterviewId={}, jobId={}",
                        targetInterviewId, source.getId(), jobId);
                return new ReuseResult(ReuseOutcome.NEEDS_ASR, newNormalizedKey);
            }
        } catch (RuntimeException ex) {
            if (!normalizedKeyCommitted) {
                bestEffortDeleteOssObject(newNormalizedKey);
            }
            throw ex;
        }
    }

    private SourceSnapshot selectBestReusableCandidate(InterviewRecord target, List<InterviewRecord> candidates) {
        Long targetInterviewId = target.getId();
        SourceSnapshot bestTier2 = null;
        SourceSnapshot bestTier3 = null;

        for (InterviewRecord candidate : candidates) {
            if (!hasReusableNormalizedAudio(candidate, targetInterviewId)) {
                continue;
            }
            if (isValidReusableSource(candidate, targetInterviewId)
                    && Objects.equals(candidate.getExpectedSpeakerCount(), target.getExpectedSpeakerCount())) {
                List<TranscriptSegment> segments = store.listTranscriptSegments(candidate.getId());
                if (segments != null && !segments.isEmpty()) {
                    boolean sameScene = InterviewType.orDefault(candidate.getInterviewType())
                            == InterviewType.orDefault(target.getInterviewType());
                    if (sameScene && !hasManualEdits(segments)) {
                        return new SourceSnapshot(ReuseTier.FULL, candidate, segments);
                    }
                    if (bestTier2 == null) {
                        bestTier2 = new SourceSnapshot(ReuseTier.RAW_FOR_PROOFREAD, candidate, segments);
                    }
                    continue;
                }
            }
            if (bestTier3 == null) {
                bestTier3 = new SourceSnapshot(ReuseTier.AUDIO_ONLY, candidate, List.of());
            }
        }
        return bestTier2 != null ? bestTier2 : bestTier3;
    }

    private static boolean hasReusableNormalizedAudio(InterviewRecord source, Long targetInterviewId) {
        if (source == null || targetInterviewId.equals(source.getId())) {
            return false;
        }
        if (Boolean.TRUE.equals(source.getDeleted())) {
            return false;
        }
        return source.getNormalizedAudioKey() != null && !source.getNormalizedAudioKey().isBlank();
    }

    private static boolean hasValidFingerprint(InterviewRecord record) {
        return record.getUserId() != null
                && record.getAudioMd5() != null
                && !record.getAudioMd5().isBlank()
                && record.getAudioFileSize() != null
                && record.getAudioFileSize() > 0;
    }

    private static boolean isValidReusableSource(InterviewRecord source, Long targetInterviewId) {
        if (source == null || targetInterviewId.equals(source.getId())) {
            return false;
        }
        if (Boolean.TRUE.equals(source.getDeleted())) {
            return false;
        }
        AnalysisStatus status = source.getAnalysisStatus();
        if (status != AnalysisStatus.READY_FOR_EXTRACT
                && status != AnalysisStatus.EXTRACTING
                && status != AnalysisStatus.COMPLETED
                && status != AnalysisStatus.EXTRACT_FAILED) {
            return false;
        }
        return source.getNormalizedAudioKey() != null && !source.getNormalizedAudioKey().isBlank();
    }

    private static boolean hasManualEdits(List<TranscriptSegment> segments) {
        for (TranscriptSegment seg : segments) {
            if (seg.getEditSource() == EditSource.MANUAL) {
                return true;
            }
            if (seg.getStatus() != null && seg.getStatus() != SegmentStatus.ACTIVE) {
                return true;
            }
        }
        return false;
    }

    private static List<TranscriptSegment> deepCopySegments(
            List<TranscriptSegment> sourceSegments,
            Long targetInterviewId,
            boolean restoreRawOnly) {
        List<TranscriptSegment> result = new ArrayList<>(sourceSegments.size());
        for (TranscriptSegment src : sourceSegments) {
            TranscriptSegment copy = new TranscriptSegment();
            copy.setId(null);
            copy.setInterviewId(targetInterviewId);
            copy.setSeqId(src.getSeqId());
            copy.setStartMs(src.getStartMs());
            copy.setEndMs(src.getEndMs());
            copy.setRawSpeakerId(src.getRawSpeakerId());
            copy.setRawText(src.getRawText());
            copy.setStatus(SegmentStatus.ACTIVE);
            copy.setMergedIntoSeqId(null);
            if (restoreRawOnly) {
                copy.setSpeakerId(src.getRawSpeakerId());
                copy.setEditedText(src.getRawText());
                copy.setEditSource(EditSource.RAW);
            } else {
                copy.setSpeakerId(src.getSpeakerId());
                copy.setEditedText(src.getEditedText());
                copy.setEditSource(src.getEditSource() != null ? src.getEditSource() : EditSource.RAW);
            }
            result.add(copy);
        }
        return result;
    }

    /**
     * Resumes ASR polling for a job recovered on startup that already persisted external_task_id.
     */
    public void executeResumeAsrPolling(Long jobId) {
        executeResumeAsrPolling(jobId, false, null);
    }

    public void executeResumeAsrPolling(Long jobId, boolean rethrowRetryable) {
        executeResumeAsrPolling(jobId, rethrowRetryable, null);
    }

    public void executeResumeAsrPolling(Long jobId, boolean rethrowRetryable, Integer expectedVersion) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }
        String externalTaskId = job.getExternalTaskId();
        if (externalTaskId == null || externalTaskId.isBlank()) {
            handleFailure(interviewId, jobId, expectedVersion, JobStage.TRANSCRIBING,
                    new IllegalStateException("缺少外部转写任务 ID，无法恢复轮询"));
            return;
        }

        JobStage activeStage = JobStage.TRANSCRIBING;
        registerHeartbeat(jobId, expectedVersion);
        try {
            if (isCheckpoint2Ready(interviewId)) {
                if (expectedVersion == null) {
                    LocalDateTime startedAt = job.getStartedAt() != null ? job.getStartedAt() : LocalDateTime.now();
                    boolean started = store.markJobRunning(jobId, JobStage.PROOFREADING, startedAt);
                    if (!started || shouldAbort(interviewId, jobId, null)) {
                        return;
                    }
                }
                activeStage = JobStage.PROOFREADING;
                boolean advanced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    boolean ok = store.advanceToProofreadingIfNotDeleted(interviewId, jobId, expectedVersion);
                    if (!ok) {
                        status.setRollbackOnly();
                    }
                    return ok;
                }));
                if (!advanced) {
                    cancelOnlyIfInterviewDeleted(interviewId, jobId);
                    return;
                }
                runProofreadStage(interviewId, jobId, expectedVersion);
                return;
            }

            if (expectedVersion == null) {
                LocalDateTime startedAt = job.getStartedAt() != null ? job.getStartedAt() : LocalDateTime.now();
                boolean started = store.markJobRunning(jobId, JobStage.TRANSCRIBING, startedAt);
                if (!started || shouldAbort(interviewId, jobId, null)) {
                    return;
                }
            } else if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return;
            }
            boolean transcriptSaved = runTranscribeStage(interviewId, jobId, expectedVersion, null, externalTaskId);
            if (!transcriptSaved) {
                return;
            }
            activeStage = JobStage.PROOFREADING;
            runProofreadStage(interviewId, jobId, expectedVersion);
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                throw wrapRetryable(ex);
            }
            handleFailure(interviewId, jobId, expectedVersion, activeStage, ex);
        } finally {
            unregisterHeartbeat(jobId, expectedVersion);
        }
    }

    public void executeProofreadOnly(Long jobId) {
        executeProofreadOnly(jobId, false, null);
    }

    public void executeProofreadOnly(Long jobId, boolean rethrowRetryable) {
        executeProofreadOnly(jobId, rethrowRetryable, null);
    }

    public void executeProofreadOnly(Long jobId, boolean rethrowRetryable, Integer expectedVersion) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }
        registerHeartbeat(jobId, expectedVersion);
        try {
            if (expectedVersion == null) {
                boolean started = store.markJobRunning(jobId, JobStage.PROOFREADING, LocalDateTime.now());
                if (!started || shouldAbort(interviewId, jobId, null)) {
                    return;
                }
            } else if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return;
            }
            runProofreadStage(interviewId, jobId, expectedVersion);
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                throw wrapRetryable(ex);
            }
            handleFailure(interviewId, jobId, expectedVersion, JobStage.PROOFREADING, ex);
        } finally {
            unregisterHeartbeat(jobId, expectedVersion);
        }
    }

    private static RetryablePipelineException wrapRetryable(Exception ex) {
        if (ex instanceof RetryablePipelineException retryable) {
            return retryable;
        }
        return new RetryablePipelineException(sanitizeErrorMessage(ex), ex);
    }

    private String runTranscodeStage(Long interviewId, Long jobId, Integer expectedVersion) throws IOException {
        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return null;
        }

        String normalizedKey = record.getNormalizedAudioKey();
        if (normalizedKey != null && !normalizedKey.isBlank()) {
            // Checkpoint 1: verify OSS object existence. Network/5xx errors propagate as retryable errors
            // and MUST NOT clear the pointer or trigger redundant FFmpeg transcoding.
            boolean exists = audioStorageService.doesObjectExist(normalizedKey);
            if (exists) {
                log.info("Checkpoint 1 hit (normalized audio verified in OSS): interviewId={}, jobId={}, key={}",
                        interviewId, jobId, normalizedKey);
                boolean advanced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                    boolean updated = store.updateNormalizedAudioIfNotDeleted(
                            interviewId, jobId, expectedVersion, normalizedKey, record.getAudioDurationMs());
                    if (!updated) {
                        status.setRollbackOnly();
                    }
                    return updated;
                }));
                if (!advanced) {
                    cancelOnlyIfInterviewDeleted(interviewId, jobId);
                    return null;
                }
                return normalizedKey;
            }
            // OSS explicitly reported object missing -> self-heal by clearing dirty pointer and re-transcoding.
            log.warn("Checkpoint 1 OSS object missing; clearing dirty normalized_audio_key and re-transcoding: "
                            + "interviewId={}, jobId={}, key={}",
                    interviewId, jobId, normalizedKey);
            boolean cleared = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                boolean ok = store.clearNormalizedAudioKeyIfNotDeleted(interviewId, jobId, expectedVersion);
                if (!ok) {
                    status.setRollbackOnly();
                }
                return ok;
            }));
            if (!cleared) {
                cancelOnlyIfInterviewDeleted(interviewId, jobId);
                return null;
            }
        }

        String originalAudioKey = record.getOriginalAudioKey();
        if (originalAudioKey == null || originalAudioKey.isBlank()) {
            throw new IllegalStateException("面试档案缺少原始录音文件，无法转码");
        }

        Path downloadedFile = null;
        Path transcodedFile = null;
        String uploadedNormalizedKey = null;
        boolean normalizedKeyCommitted = false;
        try {
            downloadedFile = audioStorageService.downloadToTempFile(originalAudioKey, extractSuffix(originalAudioKey));
            if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return null;
            }

            AudioProcessResult processResult = audioPreprocessor.normalizeToMono16kMp3(downloadedFile);
            if (processResult == null || processResult.outputFile() == null) {
                throw new IllegalStateException("音频转码未生成有效输出文件");
            }
            transcodedFile = processResult.outputFile();

            if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return null;
            }

            String targetKey = "interviews/" + interviewId + "/normalized/" + UUID.randomUUID() + ".mp3";
            long contentLength = Files.size(transcodedFile);
            try (InputStream in = Files.newInputStream(transcodedFile)) {
                audioStorageService.upload(targetKey, in, contentLength, "audio/mpeg");
            }
            uploadedNormalizedKey = targetKey;

            long durationMs = processResult.durationMs();
            boolean advanced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                boolean updated = store.updateNormalizedAudioIfNotDeleted(
                        interviewId, jobId, expectedVersion, targetKey, durationMs);
                if (!updated) {
                    status.setRollbackOnly();
                }
                return updated;
            }));
            if (!advanced) {
                bestEffortDeleteOssObject(uploadedNormalizedKey);
                cancelOnlyIfInterviewDeleted(interviewId, jobId);
                return null;
            }
            normalizedKeyCommitted = true;
            return targetKey;
        } catch (RuntimeException | IOException ex) {
            if (!normalizedKeyCommitted && uploadedNormalizedKey != null) {
                bestEffortDeleteOssObject(uploadedNormalizedKey);
            }
            throw ex;
        } finally {
            deleteTempFileQuietly(transcodedFile);
            deleteTempFileQuietly(downloadedFile);
        }
    }

    private boolean runTranscribeStage(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            String normalizedAudioKey,
            String existingExternalTaskId) {
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return false;
        }

        String externalTaskId = existingExternalTaskId;
        if (externalTaskId == null || externalTaskId.isBlank()) {
            Duration ttl = (ossProperties != null && ossProperties.getSignedUrlTtl() != null)
                    ? ossProperties.getSignedUrlTtl()
                    : DEFAULT_ASR_URL_TTL;
            PresignedUrlResult signed = audioStorageService.generatePresignedUrl(normalizedAudioKey, ttl);
            if (signed == null || signed.url() == null || signed.url().isBlank()) {
                throw new IllegalStateException("签发音频临时访问链接失败");
            }
            InterviewRecord record = store.findActiveInterview(interviewId);
            if (record == null) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return false;
            }
            Integer expectedSpeakerCount = record.getExpectedSpeakerCount();
            externalTaskId = expectedSpeakerCount == null
                    ? asrClient.submitTask(signed.url())
                    : asrClient.submitTask(signed.url(), expectedSpeakerCount);
            if (externalTaskId == null || externalTaskId.isBlank()) {
                throw new IllegalStateException("ASR 提交未返回外部任务 ID");
            }
            boolean persisted = store.updateJobExternalTaskId(jobId, expectedVersion, externalTaskId);
            if (!persisted) {
                cancelOnlyIfInterviewDeleted(interviewId, jobId);
                return false;
            }
        }

        AsrTaskResult finalResult = pollAsrUntilDone(interviewId, jobId, expectedVersion, externalTaskId);
        if (finalResult == null) {
            return false; // cancelled due to deletion or lost execution ownership
        }

        List<AsrSegment> asrSegments = finalResult.segments();
        if (asrSegments == null || asrSegments.isEmpty()) {
            throw new IllegalStateException("ASR 转写未返回任何有效句子");
        }

        List<TranscriptSegment> segments = new ArrayList<>(asrSegments.size());
        int fallbackSeq = 1;
        for (AsrSegment asrSegment : asrSegments) {
            int seqId = asrSegment.seqId() > 0 ? asrSegment.seqId() : fallbackSeq;
            fallbackSeq++;
            String speaker = (asrSegment.speakerId() != null && !asrSegment.speakerId().isBlank())
                    ? asrSegment.speakerId().trim()
                    : "0";
            String text = asrSegment.text() != null ? asrSegment.text() : "";

            TranscriptSegment entity = new TranscriptSegment();
            entity.setInterviewId(interviewId);
            entity.setSeqId(seqId);
            entity.setStartMs(asrSegment.startMs());
            entity.setEndMs(asrSegment.endMs());
            entity.setRawSpeakerId(speaker);
            entity.setSpeakerId(speaker);
            entity.setRawText(text);
            entity.setEditedText(text);
            entity.setEditSource(EditSource.RAW);
            entity.setStatus(SegmentStatus.ACTIVE);
            segments.add(entity);
        }

        boolean saved = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            boolean ok = store.saveTranscriptSegmentsIfNotDeleted(interviewId, jobId, expectedVersion, segments);
            if (!ok) {
                status.setRollbackOnly();
            }
            return ok;
        }));
        if (!saved) {
            cancelOnlyIfInterviewDeleted(interviewId, jobId);
            return false;
        }
        return true;
    }

    private AsrTaskResult pollAsrUntilDone(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            String externalTaskId) {
        for (int attempt = 0; attempt < asrMaxPollAttempts; attempt++) {
            if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return null;
            }
            AsrTaskResult result = asrClient.queryTask(externalTaskId);
            if (result == null || result.status() == null) {
                throw new IllegalStateException("ASR 查询返回空状态");
            }
            if (result.status() == AsrTaskStatus.SUCCEEDED) {
                return result;
            }
            if (result.status() == AsrTaskStatus.FAILED) {
                String msg = (result.errorMessage() != null && !result.errorMessage().isBlank())
                        ? result.errorMessage()
                        : "ASR 转写任务失败";
                throw new IllegalStateException(msg);
            }
            if (asrPollIntervalMs > 0) {
                try {
                    Thread.sleep(asrPollIntervalMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("ASR 轮询线程被中断", ie);
                }
            }
        }
        throw new IllegalStateException("ASR 转写轮询超时");
    }

    private void runProofreadStage(Long interviewId, Long jobId, Integer expectedVersion) {
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }
        List<TranscriptSegment> segments = store.listTranscriptSegments(interviewId);
        if (segments == null || segments.isEmpty()) {
            throw new IllegalStateException("逐字稿为空，无法执行 AI 校对");
        }

        Map<Integer, TranscriptSegment> segmentMap = new HashMap<>(segments.size());
        List<TranscriptPromptLine> promptLines = new ArrayList<>(segments.size());
        for (TranscriptSegment seg : segments) {
            if (!TranscriptService.isActive(seg)) {
                continue;
            }
            segmentMap.put(seg.getSeqId(), seg);
            promptLines.add(new TranscriptPromptLine(seg.getSeqId(), seg.getSpeakerId(), seg.getEditedText()));
        }
        if (promptLines.isEmpty()) {
            throw new IllegalStateException("无有效逐字稿句子，无法执行 AI 校对");
        }

        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return;
        }
        InterviewType interviewType = InterviewType.orDefault(record.getInterviewType());
        ProofreadResult proofreadResult = interviewType == InterviewType.TECH_JOB
                ? llmClient.proofreadTranscript(promptLines)
                : llmClient.proofreadTranscript(promptLines, interviewType);
        if (proofreadResult == null) {
            throw new IllegalStateException("AI 校对返回空结果");
        }

        // Filter out invalid seq_ids and strictly protect MANUAL segments in memory as well as SQL.
        List<TranscriptPatch> applicablePatches = new ArrayList<>();
        if (proofreadResult.patches() != null) {
            for (TranscriptPatch patch : proofreadResult.patches()) {
                if (patch == null) {
                    continue;
                }
                TranscriptSegment existing = segmentMap.get(patch.seqId());
                if (existing == null || existing.getEditSource() == EditSource.MANUAL) {
                    continue;
                }
                boolean hasSpeaker = patch.speakerId() != null && !patch.speakerId().isBlank();
                boolean hasText = patch.editedText() != null && !patch.editedText().isBlank();
                if (hasSpeaker || hasText) {
                    applicablePatches.add(patch);
                }
            }
        }

        boolean applied = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            boolean ok = store.applyProofreadPatchesIfNotDeleted(
                    interviewId,
                    jobId,
                    expectedVersion,
                    applicablePatches,
                    proofreadResult.promptTokens(),
                    proofreadResult.completionTokens(),
                    LocalDateTime.now());
            if (!ok) {
                status.setRollbackOnly();
            }
            return ok;
        }));
        if (!applied) {
            cancelOnlyIfInterviewDeleted(interviewId, jobId);
        }
    }

    private void handleFailure(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            JobStage stage,
            Exception ex) {
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }
        String message = sanitizeErrorMessage(ex);
        AnalysisStatus failedStatus = (stage == JobStage.PROOFREADING)
                ? AnalysisStatus.PROOFREAD_FAILED
                : AnalysisStatus.TRANSCRIBE_FAILED;
        log.warn("StageOneExecutor failed: interviewId={}, jobId={}, stage={}, reason={}",
                interviewId, jobId, stage, message);
        transactionTemplate.executeWithoutResult(status -> {
            if (store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            if (expectedVersion == null && isJobCancelled(jobId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            boolean marked = store.markJobFailed(jobId, expectedVersion, message, LocalDateTime.now());
            if (!marked) {
                status.setRollbackOnly();
                return;
            }
            store.updateInterviewStatusIfNotDeleted(interviewId, failedStatus, message, false);
        });
    }

    private boolean shouldAbort(Long interviewId, Long jobId, Integer expectedVersion) {
        if (store.isInterviewDeleted(interviewId)) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return true;
        }
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return true;
        }
        if (expectedVersion != null
                && (job.getStatus() != JobStatus.RUNNING
                        || !expectedVersion.equals(job.getExecutionVersion()))) {
            log.warn("StageOneExecutor lost execution ownership: jobId={}, expectedVersion={}, actualStatus={}, actualVersion={}",
                    jobId, expectedVersion, job.getStatus(), job.getExecutionVersion());
            return true;
        }
        return false;
    }

    private void cancelOnlyIfInterviewDeleted(Long interviewId, Long jobId) {
        if (store.isInterviewDeleted(interviewId)) {
            store.markJobCancelled(jobId, LocalDateTime.now());
        }
    }

    private void registerHeartbeat(Long jobId, Integer expectedVersion) {
        if (heartbeatManager != null && expectedVersion != null) {
            heartbeatManager.register(jobId, expectedVersion);
        }
    }

    private void unregisterHeartbeat(Long jobId, Integer expectedVersion) {
        if (heartbeatManager != null && expectedVersion != null) {
            heartbeatManager.unregister(jobId, expectedVersion);
        }
    }

    private boolean isJobCancelled(Long jobId) {
        AnalysisJob job = store.findJobById(jobId);
        return job == null || job.getStatus() == JobStatus.CANCELLED;
    }

    private void bestEffortDeleteOssObject(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            audioStorageService.deleteIfExists(objectKey);
        } catch (RuntimeException ex) {
            log.warn("Failed to cleanup orphan OSS object {}: {}", objectKey, ex.getMessage());
        }
    }

    private static void deleteTempFileQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Failed to delete temp file {}: {}", path, ex.getMessage());
        }
    }

    private static String extractSuffix(String objectKey) {
        int dot = objectKey.lastIndexOf('.');
        if (dot >= 0 && dot < objectKey.length() - 1) {
            return objectKey.substring(dot);
        }
        return ".audio";
    }

    private static String sanitizeErrorMessage(Exception ex) {
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank()) {
            msg = ex.getClass().getSimpleName();
        }
        return msg.length() <= MAX_ERROR_LENGTH ? msg : msg.substring(0, MAX_ERROR_LENGTH);
    }
}
