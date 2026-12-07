package com.interviewreplay.pipeline;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class MyBatisPipelineStore implements PipelineStore {

    private static final int MAX_ERROR_LENGTH = 1024;
    private static final List<JobStatus> INCOMPLETE_STATUSES = List.of(JobStatus.QUEUED, JobStatus.RUNNING);
    private static final List<AnalysisStatus> IN_PROGRESS_INTERVIEW_STATUSES = List.of(
            AnalysisStatus.TRANSCODING,
            AnalysisStatus.TRANSCRIBING,
            AnalysisStatus.PROOFREADING,
            AnalysisStatus.EXTRACTING);
    private static final List<AnalysisStatus> REUSABLE_SOURCE_STATUSES = List.of(
            AnalysisStatus.READY_FOR_EXTRACT,
            AnalysisStatus.EXTRACTING,
            AnalysisStatus.COMPLETED,
            AnalysisStatus.EXTRACT_FAILED);

    private final InterviewRecordMapper interviewRecordMapper;
    private final AnalysisJobMapper analysisJobMapper;
    private final TranscriptSegmentMapper transcriptSegmentMapper;
    private final InterviewQaMapper interviewQaMapper;

    public MyBatisPipelineStore(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper) {
        this.interviewRecordMapper = interviewRecordMapper;
        this.analysisJobMapper = analysisJobMapper;
        this.transcriptSegmentMapper = transcriptSegmentMapper;
        this.interviewQaMapper = interviewQaMapper;
    }

    @Override
    public InterviewRecord findActiveInterview(Long interviewId) {
        return interviewRecordMapper.selectOne(new LambdaQueryWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false));
    }

    @Override
    public InterviewRecord findInterviewById(Long interviewId) {
        return interviewRecordMapper.selectById(interviewId);
    }

    @Override
    public boolean isInterviewDeleted(Long interviewId) {
        InterviewRecord record = interviewRecordMapper.selectById(interviewId);
        return record == null || Boolean.TRUE.equals(record.getDeleted());
    }

    @Override
    public boolean casTransitionInterview(
            Long interviewId,
            AnalysisStatus expectedStatus,
            AnalysisStatus targetStatus,
            String lastErrorMessage,
            boolean clearLastError) {
        LambdaUpdateWrapper<InterviewRecord> wrapper = new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getAnalysisStatus, expectedStatus)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getAnalysisStatus, targetStatus);
        if (clearLastError) {
            wrapper.set(InterviewRecord::getLastErrorMessage, null);
        } else if (lastErrorMessage != null) {
            wrapper.set(InterviewRecord::getLastErrorMessage, truncate(lastErrorMessage));
        }
        return interviewRecordMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean updateInterviewStatusIfNotDeleted(
            Long interviewId,
            AnalysisStatus targetStatus,
            String lastErrorMessage,
            boolean clearLastError) {
        LambdaUpdateWrapper<InterviewRecord> wrapper = new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getAnalysisStatus, targetStatus);
        if (clearLastError) {
            wrapper.set(InterviewRecord::getLastErrorMessage, null);
        } else if (lastErrorMessage != null) {
            wrapper.set(InterviewRecord::getLastErrorMessage, truncate(lastErrorMessage));
        }
        return interviewRecordMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean updateNormalizedAudioIfNotDeleted(
            Long interviewId,
            String normalizedAudioKey,
            Long audioDurationMs) {
        LambdaUpdateWrapper<InterviewRecord> wrapper = new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getNormalizedAudioKey, normalizedAudioKey)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.TRANSCRIBING)
                .set(InterviewRecord::getLastErrorMessage, null);
        if (audioDurationMs != null && audioDurationMs > 0) {
            wrapper.set(InterviewRecord::getAudioDurationMs, audioDurationMs);
        }
        return interviewRecordMapper.update(null, wrapper) == 1;
    }

    @Override
    public void insertJob(AnalysisJob job) {
        analysisJobMapper.insert(job);
    }

    @Override
    public AnalysisJob findJobById(Long jobId) {
        return analysisJobMapper.selectById(jobId);
    }

    @Override
    public AnalysisJob findLatestJob(Long interviewId) {
        return analysisJobMapper.selectOne(new LambdaQueryWrapper<AnalysisJob>()
                .eq(AnalysisJob::getInterviewId, interviewId)
                .orderByDesc(AnalysisJob::getCreatedAt)
                .orderByDesc(AnalysisJob::getId)
                .last("LIMIT 1"));
    }

    @Override
    public List<AnalysisJob> findIncompleteJobs() {
        return analysisJobMapper.selectList(new LambdaQueryWrapper<AnalysisJob>()
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .orderByAsc(AnalysisJob::getId));
    }

    @Override
    public boolean markJobRunning(Long jobId, JobStage stage, LocalDateTime startedAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getStatus, JobStatus.RUNNING)
                .set(AnalysisJob::getCurrentStage, stage);
        if (startedAt != null) {
            wrapper.set(AnalysisJob::getStartedAt, startedAt);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean claimQueuedJob(Long jobId, JobStage stage, LocalDateTime startedAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.QUEUED)
                .set(AnalysisJob::getStatus, JobStatus.RUNNING);
        if (stage != null) {
            wrapper.set(AnalysisJob::getCurrentStage, stage);
        }
        if (startedAt != null) {
            wrapper.set(AnalysisJob::getStartedAt, startedAt);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean releaseRunningJobToQueued(Long jobId, String errorMessage) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                .set(AnalysisJob::getStatus, JobStatus.QUEUED)
                .set(AnalysisJob::getErrorMessage, truncate(errorMessage));
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean markJobMqSent(Long jobId, String msgId, LocalDateTime sentAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getMqSendStatus, MqSendStatus.PENDING)
                .set(AnalysisJob::getMqSendStatus, MqSendStatus.SENT)
                .set(AnalysisJob::getMqMsgId, msgId)
                .set(AnalysisJob::getMqLastSendAt, sentAt != null ? sentAt : LocalDateTime.now());
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean recordJobMqSendAttempt(Long jobId, LocalDateTime attemptedAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getMqSendStatus, MqSendStatus.PENDING)
                .eq(AnalysisJob::getStatus, JobStatus.QUEUED)
                .setSql("mq_send_retry_count = mq_send_retry_count + 1")
                .set(AnalysisJob::getMqLastSendAt, attemptedAt != null ? attemptedAt : LocalDateTime.now());
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean markJobMqSendFailed(Long jobId, String errorMessage, LocalDateTime failedAt) {
        LocalDateTime ts = failedAt != null ? failedAt : LocalDateTime.now();
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getMqSendStatus, MqSendStatus.PENDING)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getMqSendStatus, MqSendStatus.FAILED)
                .set(AnalysisJob::getMqLastSendAt, ts)
                .set(AnalysisJob::getStatus, JobStatus.FAILED)
                .set(AnalysisJob::getErrorMessage, truncate(errorMessage))
                .set(AnalysisJob::getFinishedAt, ts);
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public List<AnalysisJob> findPendingMqJobsCreatedBefore(LocalDateTime cutoff, int limit) {
        int safeLimit = Math.max(1, limit);
        return analysisJobMapper.selectList(new LambdaQueryWrapper<AnalysisJob>()
                .eq(AnalysisJob::getMqSendStatus, MqSendStatus.PENDING)
                .eq(AnalysisJob::getStatus, JobStatus.QUEUED)
                .le(AnalysisJob::getCreatedAt, cutoff)
                .orderByAsc(AnalysisJob::getCreatedAt)
                .orderByAsc(AnalysisJob::getId)
                .last("LIMIT " + safeLimit));
    }

    @Override
    public boolean markInterviewFailedIfLatestJob(
            Long interviewId,
            Long jobId,
            AnalysisStatus failedStatus,
            String errorMessage) {
        AnalysisJob latest = findLatestJob(interviewId);
        if (latest == null || !jobId.equals(latest.getId())) {
            return false;
        }
        LambdaUpdateWrapper<InterviewRecord> wrapper = new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .in(InterviewRecord::getAnalysisStatus, IN_PROGRESS_INTERVIEW_STATUSES)
                .set(InterviewRecord::getAnalysisStatus, failedStatus)
                .set(InterviewRecord::getLastErrorMessage, truncate(errorMessage));
        return interviewRecordMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean updateJobStage(Long jobId, JobStage stage) {
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getCurrentStage, stage)) == 1;
    }

    @Override
    public boolean updateJobExternalTaskId(Long jobId, String externalTaskId) {
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getExternalTaskId, externalTaskId)) == 1;
    }

    @Override
    public boolean markJobSucceeded(
            Long jobId,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getStatus, JobStatus.SUCCEEDED)
                .set(AnalysisJob::getErrorMessage, null)
                .set(AnalysisJob::getFinishedAt, finishedAt);
        if (promptTokens != null) {
            wrapper.set(AnalysisJob::getPromptTokens, promptTokens);
        }
        if (completionTokens != null) {
            wrapper.set(AnalysisJob::getCompletionTokens, completionTokens);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean markJobFailed(Long jobId, String errorMessage, LocalDateTime finishedAt) {
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getStatus, JobStatus.FAILED)
                .set(AnalysisJob::getErrorMessage, errorMessage)
                .set(AnalysisJob::getFinishedAt, finishedAt)) == 1;
    }

    @Override
    public boolean markJobCancelled(Long jobId, LocalDateTime finishedAt) {
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getStatus, JobStatus.CANCELLED)
                .set(AnalysisJob::getFinishedAt, finishedAt)) == 1;
    }

    @Override
    public List<TranscriptSegment> listTranscriptSegments(Long interviewId) {
        return transcriptSegmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getInterviewId, interviewId)
                .orderByAsc(TranscriptSegment::getSeqId));
    }

    @Override
    public InterviewRecord findLatestReusableSource(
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
        LambdaQueryWrapper<InterviewRecord> wrapper = new LambdaQueryWrapper<InterviewRecord>()
                .eq(InterviewRecord::getUserId, userId)
                .eq(InterviewRecord::getAudioMd5, audioMd5)
                .eq(InterviewRecord::getAudioFileSize, audioFileSize)
                .eq(InterviewRecord::getDeleted, false)
                .in(InterviewRecord::getAnalysisStatus, REUSABLE_SOURCE_STATUSES)
                .isNotNull(InterviewRecord::getNormalizedAudioKey)
                .ne(InterviewRecord::getNormalizedAudioKey, "")
                .orderByDesc(InterviewRecord::getId)
                .last("LIMIT 1");
        if (excludeInterviewId != null) {
            wrapper.ne(InterviewRecord::getId, excludeInterviewId);
        }
        return interviewRecordMapper.selectOne(wrapper);
    }

    @Override
    public boolean saveReusedTranscriptAndCompleteIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments,
            LocalDateTime finishedAt) {
        LambdaUpdateWrapper<InterviewRecord> wrapper = new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getNormalizedAudioKey, normalizedAudioKey)
                .set(InterviewRecord::getTranscriptVersion, 1)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.READY_FOR_EXTRACT)
                .set(InterviewRecord::getLastErrorMessage, null);
        if (audioDurationMs != null && audioDurationMs > 0) {
            wrapper.set(InterviewRecord::getAudioDurationMs, audioDurationMs);
        }
        int updated = interviewRecordMapper.update(null, wrapper);
        if (updated != 1) {
            return false;
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        replaceTranscriptSegments(interviewId, segments);
        return markJobSucceeded(jobId, 0, 0, finishedAt);
    }

    @Override
    public boolean saveReusedRawTranscriptForProofreadIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments) {
        LambdaUpdateWrapper<InterviewRecord> wrapper = new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getNormalizedAudioKey, normalizedAudioKey)
                .set(InterviewRecord::getTranscriptVersion, 1)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.PROOFREADING)
                .set(InterviewRecord::getLastErrorMessage, null);
        if (audioDurationMs != null && audioDurationMs > 0) {
            wrapper.set(InterviewRecord::getAudioDurationMs, audioDurationMs);
        }
        int updated = interviewRecordMapper.update(null, wrapper);
        if (updated != 1) {
            return false;
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        replaceTranscriptSegments(interviewId, segments);
        updateJobStage(jobId, JobStage.PROOFREADING);
        return true;
    }

    private void replaceTranscriptSegments(Long interviewId, List<TranscriptSegment> segments) {
        List<Long> existingSegmentIds = transcriptSegmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                        .select(TranscriptSegment::getId)
                        .eq(TranscriptSegment::getInterviewId, interviewId))
                .stream()
                .map(TranscriptSegment::getId)
                .toList();
        if (!existingSegmentIds.isEmpty()) {
            transcriptSegmentMapper.deleteByIds(existingSegmentIds);
        }
        for (TranscriptSegment segment : segments) {
            transcriptSegmentMapper.insert(segment);
        }
    }

    @Override
    public boolean saveTranscriptSegmentsIfNotDeleted(
            Long interviewId,
            Long jobId,
            List<TranscriptSegment> segments) {
        // Lock interview row first with deleted = 0 to serialize against concurrent DELETE.
        int updated = interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getTranscriptVersion, 1)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.PROOFREADING)
                .set(InterviewRecord::getLastErrorMessage, null));
        if (updated != 1) {
            return false;
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        List<Long> existingSegmentIds = transcriptSegmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                        .select(TranscriptSegment::getId)
                        .eq(TranscriptSegment::getInterviewId, interviewId))
                .stream()
                .map(TranscriptSegment::getId)
                .toList();
        if (!existingSegmentIds.isEmpty()) {
            transcriptSegmentMapper.deleteByIds(existingSegmentIds);
        }
        for (TranscriptSegment segment : segments) {
            transcriptSegmentMapper.insert(segment);
        }
        updateJobStage(jobId, JobStage.PROOFREADING);
        return true;
    }

    @Override
    public boolean applyProofreadPatchesIfNotDeleted(
            Long interviewId,
            Long jobId,
            List<TranscriptPatch> patches,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        int updated = interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.READY_FOR_EXTRACT)
                .set(InterviewRecord::getLastErrorMessage, null));
        if (updated != 1) {
            return false;
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        if (patches != null) {
            for (TranscriptPatch patch : patches) {
                boolean hasSpeaker = patch.speakerId() != null && !patch.speakerId().isBlank();
                boolean hasText = patch.editedText() != null && !patch.editedText().isBlank();
                if (!hasSpeaker && !hasText) {
                    continue;
                }
                LambdaUpdateWrapper<TranscriptSegment> wrapper = new LambdaUpdateWrapper<TranscriptSegment>()
                        .eq(TranscriptSegment::getInterviewId, interviewId)
                        .eq(TranscriptSegment::getSeqId, patch.seqId())
                        .ne(TranscriptSegment::getEditSource, EditSource.MANUAL)
                        .set(TranscriptSegment::getEditSource, EditSource.AI);
                if (hasSpeaker) {
                    wrapper.set(TranscriptSegment::getSpeakerId, patch.speakerId().trim());
                }
                if (hasText) {
                    wrapper.set(TranscriptSegment::getEditedText, patch.editedText());
                }
                transcriptSegmentMapper.update(null, wrapper);
            }
        }
        return markJobSucceeded(jobId, promptTokens, completionTokens, finishedAt);
    }

    @Override
    public boolean atomicallyReplaceQasIfNotDeleted(
            Long interviewId,
            Long jobId,
            int inputTranscriptVersion,
            List<InterviewQa> newQas,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        int updated = interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.COMPLETED)
                .set(InterviewRecord::getLastErrorMessage, null)
                .set(InterviewRecord::getQaCount, newQas.size())
                .set(InterviewRecord::getQaSourceVersion, inputTranscriptVersion)
                .set(InterviewRecord::getQaManuallyModified, false));
        if (updated != 1) {
            return false;
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        List<Long> existingQaIds = interviewQaMapper.selectList(new LambdaQueryWrapper<InterviewQa>()
                        .select(InterviewQa::getId)
                        .eq(InterviewQa::getInterviewId, interviewId))
                .stream()
                .map(InterviewQa::getId)
                .toList();
        if (!existingQaIds.isEmpty()) {
            interviewQaMapper.deleteByIds(existingQaIds);
        }
        for (InterviewQa qa : newQas) {
            interviewQaMapper.insert(qa);
        }
        return markJobSucceeded(jobId, promptTokens, completionTokens, finishedAt);
    }

    private boolean isJobCancelled(Long jobId) {
        AnalysisJob job = analysisJobMapper.selectById(jobId);
        return job == null || job.getStatus() == JobStatus.CANCELLED;
    }

    private static String truncate(String message) {
        if (message == null || message.length() <= MAX_ERROR_LENGTH) {
            return message;
        }
        return message.substring(0, MAX_ERROR_LENGTH);
    }
}
