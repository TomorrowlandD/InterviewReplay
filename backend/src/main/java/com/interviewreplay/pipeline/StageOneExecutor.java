package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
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

    private final PipelineStore store;
    private final AudioStorageService audioStorageService;
    private final AudioPreprocessor audioPreprocessor;
    private final AsrClient asrClient;
    private final LlmClient llmClient;
    private final OssProperties ossProperties;
    private final TransactionTemplate transactionTemplate;

    private volatile long asrPollIntervalMs = DEFAULT_POLL_INTERVAL_MS;
    private volatile int asrMaxPollAttempts = DEFAULT_MAX_POLL_ATTEMPTS;

    @Autowired
    public StageOneExecutor(
            PipelineStore store,
            AudioStorageService audioStorageService,
            AudioPreprocessor audioPreprocessor,
            AsrClient asrClient,
            LlmClient llmClient,
            OssProperties ossProperties,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.audioStorageService = audioStorageService;
        this.audioPreprocessor = audioPreprocessor;
        this.asrClient = asrClient;
        this.llmClient = llmClient;
        this.ossProperties = ossProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    void setAsrPollingConfig(long pollIntervalMs, int maxPollAttempts) {
        this.asrPollIntervalMs = Math.max(0L, pollIntervalMs);
        this.asrMaxPollAttempts = Math.max(1, maxPollAttempts);
    }

    public void executeTranscribeAndProofread(Long jobId) {
        executeTranscribeAndProofread(jobId, false);
    }

    public void executeTranscribeAndProofread(Long jobId, boolean rethrowRetryable) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
            return;
        }

        JobStage activeStage = JobStage.TRANSCODING;
        try {
            // 1. Transcoding
            boolean started = store.markJobRunning(jobId, JobStage.TRANSCODING, LocalDateTime.now());
            if (!started || cancelIfDeletedOrCancelled(interviewId, jobId)) {
                return;
            }
            String normalizedKey = runTranscodeStage(interviewId, jobId);
            if (normalizedKey == null) {
                return; // cancelled due to deletion
            }

            // 2. ASR Transcription (submit + poll + persist segments)
            activeStage = JobStage.TRANSCRIBING;
            boolean transcriptSaved = runTranscribeStage(interviewId, jobId, normalizedKey, job.getExternalTaskId());
            if (!transcriptSaved) {
                return; // cancelled due to deletion
            }

            // 3. AI Incremental Proofreading
            activeStage = JobStage.PROOFREADING;
            runProofreadStage(interviewId, jobId);
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                throw wrapRetryable(ex);
            }
            handleFailure(interviewId, jobId, activeStage, ex);
        }
    }

    /**
     * Resumes ASR polling for a job recovered on startup that already persisted external_task_id.
     */
    public void executeResumeAsrPolling(Long jobId) {
        executeResumeAsrPolling(jobId, false);
    }

    public void executeResumeAsrPolling(Long jobId, boolean rethrowRetryable) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
            return;
        }
        String externalTaskId = job.getExternalTaskId();
        if (externalTaskId == null || externalTaskId.isBlank()) {
            handleFailure(interviewId, jobId, JobStage.TRANSCRIBING,
                    new IllegalStateException("缺少外部转写任务 ID，无法恢复轮询"));
            return;
        }

        JobStage activeStage = JobStage.TRANSCRIBING;
        try {
            LocalDateTime startedAt = job.getStartedAt() != null ? job.getStartedAt() : LocalDateTime.now();
            boolean started = store.markJobRunning(jobId, JobStage.TRANSCRIBING, startedAt);
            if (!started || cancelIfDeletedOrCancelled(interviewId, jobId)) {
                return;
            }
            boolean transcriptSaved = runTranscribeStage(interviewId, jobId, null, externalTaskId);
            if (!transcriptSaved) {
                return;
            }
            activeStage = JobStage.PROOFREADING;
            runProofreadStage(interviewId, jobId);
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                throw wrapRetryable(ex);
            }
            handleFailure(interviewId, jobId, activeStage, ex);
        }
    }

    public void executeProofreadOnly(Long jobId) {
        executeProofreadOnly(jobId, false);
    }

    public void executeProofreadOnly(Long jobId, boolean rethrowRetryable) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
            return;
        }
        try {
            boolean started = store.markJobRunning(jobId, JobStage.PROOFREADING, LocalDateTime.now());
            if (!started || cancelIfDeletedOrCancelled(interviewId, jobId)) {
                return;
            }
            runProofreadStage(interviewId, jobId);
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                throw wrapRetryable(ex);
            }
            handleFailure(interviewId, jobId, JobStage.PROOFREADING, ex);
        }
    }

    private static RetryablePipelineException wrapRetryable(Exception ex) {
        if (ex instanceof RetryablePipelineException retryable) {
            return retryable;
        }
        return new RetryablePipelineException(sanitizeErrorMessage(ex), ex);
    }

    private String runTranscodeStage(Long interviewId, Long jobId) throws IOException {
        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return null;
        }

        String normalizedKey = record.getNormalizedAudioKey();
        if (normalizedKey != null && !normalizedKey.isBlank()) {
            boolean advanced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                boolean updated = store.updateNormalizedAudioIfNotDeleted(
                        interviewId, normalizedKey, record.getAudioDurationMs());
                if (!updated || isJobCancelled(jobId)) {
                    status.setRollbackOnly();
                    return false;
                }
                store.updateJobStage(jobId, JobStage.TRANSCRIBING);
                return true;
            }));
            if (!advanced) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return null;
            }
            return normalizedKey;
        }

        String originalAudioKey = record.getOriginalAudioKey();
        if (originalAudioKey == null || originalAudioKey.isBlank()) {
            throw new IllegalStateException("面试档案缺少原始录音文件，无法转码");
        }

        Path downloadedFile = null;
        Path transcodedFile = null;
        String uploadedNormalizedKey = null;
        try {
            downloadedFile = audioStorageService.downloadToTempFile(originalAudioKey, extractSuffix(originalAudioKey));
            if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
                return null;
            }

            AudioProcessResult processResult = audioPreprocessor.normalizeToMono16kMp3(downloadedFile);
            if (processResult == null || processResult.outputFile() == null) {
                throw new IllegalStateException("音频转码未生成有效输出文件");
            }
            transcodedFile = processResult.outputFile();

            if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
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
                boolean updated = store.updateNormalizedAudioIfNotDeleted(interviewId, targetKey, durationMs);
                if (!updated || isJobCancelled(jobId)) {
                    status.setRollbackOnly();
                    return false;
                }
                store.updateJobStage(jobId, JobStage.TRANSCRIBING);
                return true;
            }));
            if (!advanced) {
                bestEffortDeleteOssObject(uploadedNormalizedKey);
                store.markJobCancelled(jobId, LocalDateTime.now());
                return null;
            }
            return targetKey;
        } finally {
            deleteTempFileQuietly(transcodedFile);
            deleteTempFileQuietly(downloadedFile);
        }
    }

    private boolean runTranscribeStage(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            String existingExternalTaskId) {
        if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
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
            externalTaskId = asrClient.submitTask(signed.url());
            if (externalTaskId == null || externalTaskId.isBlank()) {
                throw new IllegalStateException("ASR 提交未返回外部任务 ID");
            }
            store.updateJobExternalTaskId(jobId, externalTaskId);
        }

        AsrTaskResult finalResult = pollAsrUntilDone(interviewId, jobId, externalTaskId);
        if (finalResult == null) {
            return false; // cancelled due to deletion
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
            boolean ok = store.saveTranscriptSegmentsIfNotDeleted(interviewId, jobId, segments);
            if (!ok) {
                status.setRollbackOnly();
            }
            return ok;
        }));
        if (!saved) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return false;
        }
        return true;
    }

    private AsrTaskResult pollAsrUntilDone(Long interviewId, Long jobId, String externalTaskId) {
        for (int attempt = 0; attempt < asrMaxPollAttempts; attempt++) {
            if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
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

    private void runProofreadStage(Long interviewId, Long jobId) {
        if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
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

        ProofreadResult proofreadResult = llmClient.proofreadTranscript(promptLines);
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
            store.markJobCancelled(jobId, LocalDateTime.now());
        }
    }

    private void handleFailure(Long interviewId, Long jobId, JobStage stage, Exception ex) {
        if (cancelIfDeletedOrCancelled(interviewId, jobId)) {
            return;
        }
        String message = sanitizeErrorMessage(ex);
        AnalysisStatus failedStatus = (stage == JobStage.PROOFREADING)
                ? AnalysisStatus.PROOFREAD_FAILED
                : AnalysisStatus.TRANSCRIBE_FAILED;
        log.warn("StageOneExecutor failed: interviewId={}, jobId={}, stage={}, reason={}",
                interviewId, jobId, stage, message);
        transactionTemplate.executeWithoutResult(status -> {
            if (store.isInterviewDeleted(interviewId) || isJobCancelled(jobId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            store.markJobFailed(jobId, message, LocalDateTime.now());
            store.updateInterviewStatusIfNotDeleted(interviewId, failedStatus, message, false);
        });
    }

    private boolean cancelIfDeletedOrCancelled(Long interviewId, Long jobId) {
        if (store.isInterviewDeleted(interviewId) || isJobCancelled(jobId)) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return true;
        }
        return false;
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
