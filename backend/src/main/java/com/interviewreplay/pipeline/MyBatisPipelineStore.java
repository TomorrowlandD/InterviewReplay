package com.interviewreplay.pipeline;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.integration.llm.TranscriptPatch;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

@Repository
public class MyBatisPipelineStore implements PipelineStore {

    private static final int MAX_ERROR_LENGTH = 1024;
    private static final String JACKSON_TYPE_HANDLER_MAPPING =
            "typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler";
    private static final List<JobStatus> INCOMPLETE_STATUSES = List.of(JobStatus.QUEUED, JobStatus.RUNNING);
    private static final List<JobType> MAIN_PIPELINE_JOB_TYPES = List.of(
            JobType.TRANSCRIBE_AND_PROOFREAD,
            JobType.PROOFREAD_ONLY,
            JobType.EXTRACT_QA);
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
    private final InterviewSummaryMapper interviewSummaryMapper;

    public MyBatisPipelineStore(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper) {
        this(interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper, interviewQaMapper, null);
    }

    @Autowired
    public MyBatisPipelineStore(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper) {
        this.interviewRecordMapper = interviewRecordMapper;
        this.analysisJobMapper = analysisJobMapper;
        this.transcriptSegmentMapper = transcriptSegmentMapper;
        this.interviewQaMapper = interviewQaMapper;
        this.interviewSummaryMapper = interviewSummaryMapper;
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
    public boolean updateNormalizedAudioIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
            String normalizedAudioKey,
            Long audioDurationMs) {
        if (!updateNormalizedAudioIfNotDeleted(interviewId, normalizedAudioKey, audioDurationMs)) {
            return false;
        }
        if (expectedVersion != null) {
            return updateJobStage(jobId, expectedVersion, JobStage.TRANSCRIBING);
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        return updateJobStage(jobId, JobStage.TRANSCRIBING);
    }

    @Override
    public boolean clearNormalizedAudioKeyIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion) {
        int updated = interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getNormalizedAudioKey, null)
                .set(InterviewRecord::getAudioDurationMs, null)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.TRANSCODING)
                .set(InterviewRecord::getLastErrorMessage, null));
        if (updated != 1) {
            return false;
        }
        if (expectedVersion != null) {
            return updateJobStage(jobId, expectedVersion, JobStage.TRANSCODING);
        }
        return !isJobCancelled(jobId);
    }

    @Override
    public boolean advanceToProofreadingIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion) {
        int updated = interviewRecordMapper.update(null, new LambdaUpdateWrapper<InterviewRecord>()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getAnalysisStatus, AnalysisStatus.PROOFREADING)
                .set(InterviewRecord::getLastErrorMessage, null));
        if (updated != 1) {
            return false;
        }
        if (expectedVersion != null) {
            return updateJobStage(jobId, expectedVersion, JobStage.PROOFREADING);
        }
        if (isJobCancelled(jobId)) {
            return false;
        }
        return updateJobStage(jobId, JobStage.PROOFREADING);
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
                .in(AnalysisJob::getJobType, MAIN_PIPELINE_JOB_TYPES)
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
                .set(AnalysisJob::getStatus, JobStatus.RUNNING)
                .setSql("execution_version = execution_version + 1");
        if (stage != null) {
            wrapper.set(AnalysisJob::getCurrentStage, stage);
        }
        if (startedAt != null) {
            wrapper.set(AnalysisJob::getStartedAt, startedAt);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public Integer claimQueuedJobWithLease(
            Long jobId,
            JobStage stage,
            LocalDateTime startedAt,
            LocalDateTime leaseExpireAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.QUEUED)
                .set(AnalysisJob::getStatus, JobStatus.RUNNING)
                .setSql("execution_version = execution_version + 1")
                .set(AnalysisJob::getLeaseExpireAt, leaseExpireAt);
        if (stage != null) {
            wrapper.set(AnalysisJob::getCurrentStage, stage);
        }
        if (startedAt != null) {
            wrapper.set(AnalysisJob::getStartedAt, startedAt);
        }
        if (analysisJobMapper.update(null, wrapper) != 1) {
            return null;
        }
        AnalysisJob claimed = analysisJobMapper.selectById(jobId);
        if (claimed == null || claimed.getStatus() != JobStatus.RUNNING) {
            return null;
        }
        return claimed.getExecutionVersion() != null ? claimed.getExecutionVersion() : 1;
    }

    @Override
    public boolean renewJobLease(Long jobId, int expectedVersion, LocalDateTime newLeaseExpireAt) {
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                .eq(AnalysisJob::getExecutionVersion, expectedVersion)
                .set(AnalysisJob::getLeaseExpireAt, newLeaseExpireAt)) == 1;
    }

    @Override
    public List<AnalysisJob> findExpiredRunningJobs(LocalDateTime cutoff, int limit) {
        int safeLimit = Math.max(1, limit);
        return analysisJobMapper.selectList(new LambdaQueryWrapper<AnalysisJob>()
                .eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                .isNotNull(AnalysisJob::getLeaseExpireAt)
                .lt(AnalysisJob::getLeaseExpireAt, cutoff)
                .orderByAsc(AnalysisJob::getLeaseExpireAt)
                .orderByAsc(AnalysisJob::getId)
                .last("LIMIT " + safeLimit));
    }

    @Override
    public boolean reclaimExpiredRunningJob(
            Long jobId,
            int expectedVersion,
            LocalDateTime cutoff,
            LocalDateTime reclaimedAt) {
        LocalDateTime ts = reclaimedAt != null ? reclaimedAt : LocalDateTime.now();
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                .eq(AnalysisJob::getExecutionVersion, expectedVersion)
                .isNotNull(AnalysisJob::getLeaseExpireAt)
                .lt(AnalysisJob::getLeaseExpireAt, cutoff)
                .set(AnalysisJob::getStatus, JobStatus.QUEUED)
                .setSql("execution_version = execution_version + 1")
                .setSql("recovery_count = recovery_count + 1")
                .set(AnalysisJob::getLeaseExpireAt, null)
                .set(AnalysisJob::getMqSendStatus, MqSendStatus.PENDING)
                .set(AnalysisJob::getMqSendRetryCount, 0)
                .set(AnalysisJob::getMqLastSendAt, ts)) == 1;
    }

    @Override
    public boolean markExpiredJobRecoveryExhausted(
            Long jobId,
            int expectedVersion,
            LocalDateTime cutoff,
            String errorMessage,
            LocalDateTime finishedAt) {
        LocalDateTime ts = finishedAt != null ? finishedAt : LocalDateTime.now();
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                .eq(AnalysisJob::getExecutionVersion, expectedVersion)
                .isNotNull(AnalysisJob::getLeaseExpireAt)
                .lt(AnalysisJob::getLeaseExpireAt, cutoff)
                .set(AnalysisJob::getStatus, JobStatus.FAILED)
                .setSql("execution_version = execution_version + 1")
                .set(AnalysisJob::getLeaseExpireAt, null)
                .set(AnalysisJob::getErrorMessage, truncate(errorMessage))
                .set(AnalysisJob::getFinishedAt, ts)) == 1;
    }

    @Override
    public boolean releaseRunningJobToQueued(Long jobId, String errorMessage) {
        return releaseRunningJobToQueued(jobId, null, errorMessage);
    }

    @Override
    public boolean releaseRunningJobToQueued(Long jobId, Integer expectedVersion, String errorMessage) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                .set(AnalysisJob::getStatus, JobStatus.QUEUED)
                .set(AnalysisJob::getLeaseExpireAt, null)
                .set(AnalysisJob::getErrorMessage, truncate(errorMessage));
        if (expectedVersion != null) {
            wrapper.eq(AnalysisJob::getExecutionVersion, expectedVersion);
        }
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
                .apply("COALESCE(mq_last_send_at, created_at) <= {0}", cutoff)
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
        return updateJobStage(jobId, null, stage);
    }

    @Override
    public boolean updateJobStage(Long jobId, Integer expectedVersion, JobStage stage) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .set(AnalysisJob::getCurrentStage, stage);
        if (expectedVersion != null) {
            wrapper.eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                    .eq(AnalysisJob::getExecutionVersion, expectedVersion);
        } else {
            wrapper.in(AnalysisJob::getStatus, INCOMPLETE_STATUSES);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean updateJobExternalTaskId(Long jobId, String externalTaskId) {
        return updateJobExternalTaskId(jobId, null, externalTaskId);
    }

    @Override
    public boolean updateJobExternalTaskId(Long jobId, Integer expectedVersion, String externalTaskId) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .set(AnalysisJob::getExternalTaskId, externalTaskId);
        if (expectedVersion != null) {
            wrapper.eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                    .eq(AnalysisJob::getExecutionVersion, expectedVersion);
        } else {
            wrapper.in(AnalysisJob::getStatus, INCOMPLETE_STATUSES);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean markJobSucceeded(
            Long jobId,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        return markJobSucceeded(jobId, null, promptTokens, completionTokens, finishedAt);
    }

    @Override
    public boolean markJobSucceeded(
            Long jobId,
            Integer expectedVersion,
            Integer promptTokens,
            Integer completionTokens,
            LocalDateTime finishedAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .set(AnalysisJob::getStatus, JobStatus.SUCCEEDED)
                .set(AnalysisJob::getLeaseExpireAt, null)
                .set(AnalysisJob::getErrorMessage, null)
                .set(AnalysisJob::getFinishedAt, finishedAt);
        if (expectedVersion != null) {
            wrapper.eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                    .eq(AnalysisJob::getExecutionVersion, expectedVersion);
        } else {
            wrapper.in(AnalysisJob::getStatus, INCOMPLETE_STATUSES);
        }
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
        return markJobFailed(jobId, null, errorMessage, finishedAt);
    }

    @Override
    public boolean markJobFailed(
            Long jobId,
            Integer expectedVersion,
            String errorMessage,
            LocalDateTime finishedAt) {
        LambdaUpdateWrapper<AnalysisJob> wrapper = new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .set(AnalysisJob::getStatus, JobStatus.FAILED)
                .set(AnalysisJob::getLeaseExpireAt, null)
                .set(AnalysisJob::getErrorMessage, errorMessage)
                .set(AnalysisJob::getFinishedAt, finishedAt);
        if (expectedVersion != null) {
            wrapper.eq(AnalysisJob::getStatus, JobStatus.RUNNING)
                    .eq(AnalysisJob::getExecutionVersion, expectedVersion);
        } else {
            wrapper.in(AnalysisJob::getStatus, INCOMPLETE_STATUSES);
        }
        return analysisJobMapper.update(null, wrapper) == 1;
    }

    @Override
    public boolean markJobCancelled(Long jobId, LocalDateTime finishedAt) {
        return analysisJobMapper.update(null, new LambdaUpdateWrapper<AnalysisJob>()
                .eq(AnalysisJob::getId, jobId)
                .in(AnalysisJob::getStatus, INCOMPLETE_STATUSES)
                .set(AnalysisJob::getStatus, JobStatus.CANCELLED)
                .set(AnalysisJob::getLeaseExpireAt, null)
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
    public List<InterviewRecord> findReusableSources(
            Long userId,
            String audioMd5,
            Long audioFileSize,
            Long excludeInterviewId,
            int limit) {
        if (userId == null
                || audioMd5 == null
                || audioMd5.isBlank()
                || audioFileSize == null
                || audioFileSize <= 0
                || limit <= 0) {
            return List.of();
        }
        LambdaQueryWrapper<InterviewRecord> wrapper = new LambdaQueryWrapper<InterviewRecord>()
                .eq(InterviewRecord::getUserId, userId)
                .eq(InterviewRecord::getAudioMd5, audioMd5)
                .eq(InterviewRecord::getAudioFileSize, audioFileSize)
                .eq(InterviewRecord::getDeleted, false)
                .isNotNull(InterviewRecord::getNormalizedAudioKey)
                .ne(InterviewRecord::getNormalizedAudioKey, "")
                .orderByDesc(InterviewRecord::getId)
                .last("LIMIT " + limit);
        if (excludeInterviewId != null) {
            wrapper.ne(InterviewRecord::getId, excludeInterviewId);
        }
        List<InterviewRecord> list = interviewRecordMapper.selectList(wrapper);
        return list == null ? List.of() : list;
    }

    @Override
    public boolean saveReusedTranscriptAndCompleteIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments,
            LocalDateTime finishedAt) {
        return saveReusedTranscriptAndCompleteIfNotDeleted(
                interviewId, jobId, null, normalizedAudioKey, audioDurationMs, segments, finishedAt);
    }

    @Override
    public boolean saveReusedTranscriptAndCompleteIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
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
        if (expectedVersion == null && isJobCancelled(jobId)) {
            return false;
        }
        if (!markJobSucceeded(jobId, expectedVersion, 0, 0, finishedAt)) {
            return false;
        }
        replaceTranscriptSegments(interviewId, segments);
        return true;
    }

    @Override
    public boolean saveReusedRawTranscriptForProofreadIfNotDeleted(
            Long interviewId,
            Long jobId,
            String normalizedAudioKey,
            Long audioDurationMs,
            List<TranscriptSegment> segments) {
        return saveReusedRawTranscriptForProofreadIfNotDeleted(
                interviewId, jobId, null, normalizedAudioKey, audioDurationMs, segments);
    }

    @Override
    public boolean saveReusedRawTranscriptForProofreadIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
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
        if (expectedVersion == null && isJobCancelled(jobId)) {
            return false;
        }
        if (!updateJobStage(jobId, expectedVersion, JobStage.PROOFREADING)) {
            return false;
        }
        replaceTranscriptSegments(interviewId, segments);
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
        return saveTranscriptSegmentsIfNotDeleted(interviewId, jobId, null, segments);
    }

    @Override
    public boolean saveTranscriptSegmentsIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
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
        if (expectedVersion == null && isJobCancelled(jobId)) {
            return false;
        }
        if (!updateJobStage(jobId, expectedVersion, JobStage.PROOFREADING)) {
            return false;
        }
        replaceTranscriptSegments(interviewId, segments);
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
        return applyProofreadPatchesIfNotDeleted(
                interviewId, jobId, null, patches, promptTokens, completionTokens, finishedAt);
    }

    @Override
    public boolean applyProofreadPatchesIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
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
        if (expectedVersion == null && isJobCancelled(jobId)) {
            return false;
        }
        if (!markJobSucceeded(jobId, expectedVersion, promptTokens, completionTokens, finishedAt)) {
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
        return true;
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
        return atomicallyReplaceQasIfNotDeleted(
                interviewId, jobId, null, inputTranscriptVersion, newQas, promptTokens, completionTokens, finishedAt);
    }

    @Override
    public boolean atomicallyReplaceQasIfNotDeleted(
            Long interviewId,
            Long jobId,
            Integer expectedVersion,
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
        if (expectedVersion == null && isJobCancelled(jobId)) {
            return false;
        }
        if (!markJobSucceeded(jobId, expectedVersion, promptTokens, completionTokens, finishedAt)) {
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
        return true;
    }

    @Override
    public InterviewSummary findSummaryByInterviewId(Long interviewId) {
        if (interviewSummaryMapper == null) {
            return null;
        }
        return interviewSummaryMapper.selectOne(new LambdaQueryWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId));
    }

    @Override
    public void ensureSummaryRowExists(Long interviewId) {
        if (interviewSummaryMapper != null) {
            interviewSummaryMapper.insertIgnoreDefault(interviewId);
        }
    }

    @Override
    public InterviewSummary lockOrInitSummary(Long interviewId) {
        if (interviewSummaryMapper == null) {
            throw new IllegalStateException("InterviewSummaryMapper is not configured");
        }
        // Locking read (FOR UPDATE) guarantees latest committed row under InnoDB REPEATABLE READ.
        // If caller did not pre-initialize via ensureSummaryRowExists, fall back to insertIgnoreDefault.
        InterviewSummary locked = interviewSummaryMapper.selectOne(new LambdaQueryWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .last("FOR UPDATE"));
        if (locked != null) {
            return locked;
        }
        interviewSummaryMapper.insertIgnoreDefault(interviewId);
        return interviewSummaryMapper.selectOne(new LambdaQueryWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .last("FOR UPDATE"));
    }

    @Override
    public boolean beginSummaryGeneration(Long interviewId, Long jobId) {
        if (interviewSummaryMapper == null) {
            return false;
        }
        return interviewSummaryMapper.update(null, new LambdaUpdateWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .set(InterviewSummary::getStatus, SummaryStatus.GENERATING)
                .set(InterviewSummary::getActiveJobId, jobId)
                .set(InterviewSummary::getLastErrorMessage, null)) == 1;
    }

    @Override
    public boolean atomicallyReplaceSummaryIfNotDeleted(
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
        if (interviewSummaryMapper == null) {
            return false;
        }
        if (isInterviewDeleted(interviewId)) {
            return false;
        }
        if (expectedJobVersion == null && isJobCancelled(jobId)) {
            return false;
        }
        if (!markJobSucceeded(jobId, expectedJobVersion, promptTokens, completionTokens, finishedAt)) {
            return false;
        }
        LocalDateTime ts = finishedAt != null ? finishedAt : LocalDateTime.now();
        int updated = interviewSummaryMapper.update(null, new LambdaUpdateWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .eq(InterviewSummary::getActiveJobId, jobId)
                .eq(InterviewSummary::getSummaryVersion, baseSummaryVersion)
                .set(InterviewSummary::getStatus, SummaryStatus.READY)
                .set(InterviewSummary::getContentJson, content, JACKSON_TYPE_HANDLER_MAPPING)
                .set(InterviewSummary::getSourceTranscriptVersion, inputTranscriptVersion)
                .set(InterviewSummary::getPromptVersion, promptVersion)
                .set(InterviewSummary::getManuallyModified, false)
                .setSql("summary_version = summary_version + 1")
                .set(InterviewSummary::getActiveJobId, null)
                .set(InterviewSummary::getLastErrorMessage, null)
                .set(InterviewSummary::getGeneratedAt, ts));
        return updated == 1;
    }

    @Override
    public boolean markSummaryFailedIfActiveJob(Long interviewId, Long jobId, String errorMessage) {
        if (interviewSummaryMapper == null || interviewId == null || jobId == null) {
            return false;
        }
        return interviewSummaryMapper.update(null, new LambdaUpdateWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .eq(InterviewSummary::getActiveJobId, jobId)
                .set(InterviewSummary::getStatus, SummaryStatus.FAILED)
                .set(InterviewSummary::getActiveJobId, null)
                .set(InterviewSummary::getLastErrorMessage, truncate(errorMessage))) == 1;
    }

    @Override
    public boolean abortSummaryGenerationIfActiveJob(
            Long interviewId,
            Long jobId,
            SummaryStatus restoreStatus) {
        if (interviewSummaryMapper == null || interviewId == null || jobId == null) {
            return false;
        }
        SummaryStatus target = restoreStatus != null ? restoreStatus : SummaryStatus.NOT_GENERATED;
        return interviewSummaryMapper.update(null, new LambdaUpdateWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .eq(InterviewSummary::getActiveJobId, jobId)
                .set(InterviewSummary::getStatus, target)
                .set(InterviewSummary::getActiveJobId, null)
                .set(InterviewSummary::getLastErrorMessage, null)) == 1;
    }

    @Override
    public boolean updateSummaryManualEdit(
            Long interviewId,
            int expectedSummaryVersion,
            SummaryContent updatedContent) {
        if (interviewSummaryMapper == null) {
            return false;
        }
        return interviewSummaryMapper.update(null, new LambdaUpdateWrapper<InterviewSummary>()
                .eq(InterviewSummary::getInterviewId, interviewId)
                .ne(InterviewSummary::getStatus, SummaryStatus.GENERATING)
                .eq(InterviewSummary::getSummaryVersion, expectedSummaryVersion)
                .set(InterviewSummary::getContentJson, updatedContent, JACKSON_TYPE_HANDLER_MAPPING)
                .set(InterviewSummary::getManuallyModified, true)
                .setSql("summary_version = summary_version + 1")) == 1;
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
