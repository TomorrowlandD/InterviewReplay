package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.CleanupStatus;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InterviewCleanupService {
    private static final Logger log = LoggerFactory.getLogger(InterviewCleanupService.class);

    private final InterviewRecordMapper interviewRecordMapper;
    private final AnalysisJobMapper analysisJobMapper;
    private final TranscriptSegmentMapper transcriptSegmentMapper;
    private final InterviewQaMapper interviewQaMapper;
    private final InterviewSummaryMapper interviewSummaryMapper;
    private final AudioStorageService audioStorageService;

    public InterviewCleanupService(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            AudioStorageService audioStorageService) {
        this(interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper,
                interviewQaMapper, null, audioStorageService);
    }

    @Autowired
    public InterviewCleanupService(
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            TranscriptSegmentMapper transcriptSegmentMapper,
            InterviewQaMapper interviewQaMapper,
            InterviewSummaryMapper interviewSummaryMapper,
            AudioStorageService audioStorageService) {
        this.interviewRecordMapper = interviewRecordMapper;
        this.analysisJobMapper = analysisJobMapper;
        this.transcriptSegmentMapper = transcriptSegmentMapper;
        this.interviewQaMapper = interviewQaMapper;
        this.interviewSummaryMapper = interviewSummaryMapper;
        this.audioStorageService = audioStorageService;
    }

    /**
     * Marks the interview as deleted, sets cleanup status to PENDING, and cancels in-flight jobs
     * within a single transaction so in-flight pipeline stages stop writing back immediately.
     */
    @Transactional
    public InterviewRecord markDeletedAndCancelJobs(Long interviewId) {
        InterviewRecord record = interviewRecordMapper.selectOne(
                Wrappers.<InterviewRecord>lambdaQuery()
                        .eq(InterviewRecord::getId, interviewId)
                        .eq(InterviewRecord::getDeleted, false));
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        LocalDateTime now = LocalDateTime.now();
        LambdaUpdateWrapper<InterviewRecord> markDeletedUpdate = Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .set(InterviewRecord::getDeleted, true)
                .set(InterviewRecord::getCleanupStatus, CleanupStatus.PENDING)
                .set(InterviewRecord::getDeletedAt, now);
        int updated = interviewRecordMapper.update(null, markDeletedUpdate);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        LambdaUpdateWrapper<AnalysisJob> cancelJobsUpdate = Wrappers.<AnalysisJob>lambdaUpdate()
                .eq(AnalysisJob::getInterviewId, interviewId)
                .in(AnalysisJob::getStatus, List.of(JobStatus.QUEUED, JobStatus.RUNNING))
                .set(AnalysisJob::getStatus, JobStatus.CANCELLED)
                .set(AnalysisJob::getFinishedAt, now);
        analysisJobMapper.update(null, cancelJobsUpdate);

        record.setDeleted(true);
        record.setCleanupStatus(CleanupStatus.PENDING);
        record.setDeletedAt(now);
        return record;
    }

    /**
     * Physically deletes transcript segments, QA records, and OSS audio objects for a deleted
     * interview. Marks cleanup_status as COMPLETED on success or FAILED for later retry.
     */
    public boolean cleanupDeletedInterview(InterviewRecord record) {
        if (record == null || record.getId() == null) {
            return false;
        }
        Long interviewId = record.getId();
        try {
            transcriptSegmentMapper.delete(
                    Wrappers.<TranscriptSegment>lambdaQuery()
                            .eq(TranscriptSegment::getInterviewId, interviewId));
            interviewQaMapper.delete(
                    Wrappers.<InterviewQa>lambdaQuery()
                            .eq(InterviewQa::getInterviewId, interviewId));
            if (interviewSummaryMapper != null) {
                interviewSummaryMapper.delete(
                        Wrappers.<InterviewSummary>lambdaQuery()
                                .eq(InterviewSummary::getInterviewId, interviewId));
            }

            deleteOssObjectIfPresent(record.getOriginalAudioKey());
            deleteOssObjectIfPresent(record.getNormalizedAudioKey());

            updateCleanupStatus(interviewId, CleanupStatus.COMPLETED);
            return true;
        } catch (Exception ex) {
            log.warn("Failed to cleanup deleted interview {}: {}", interviewId, ex.getMessage());
            updateCleanupStatus(interviewId, CleanupStatus.FAILED);
            return false;
        }
    }

    /**
     * Retries cleanup for all deleted interviews whose cleanup_status is PENDING or FAILED.
     */
    public int retryPendingAndFailedCleanups() {
        LambdaQueryWrapper<InterviewRecord> query = Wrappers.<InterviewRecord>lambdaQuery()
                .eq(InterviewRecord::getDeleted, true)
                .in(InterviewRecord::getCleanupStatus, List.of(CleanupStatus.PENDING, CleanupStatus.FAILED));
        List<InterviewRecord> records = interviewRecordMapper.selectList(query);
        int succeeded = 0;
        for (InterviewRecord record : records) {
            if (cleanupDeletedInterview(record)) {
                succeeded++;
            }
        }
        return succeeded;
    }

    private void deleteOssObjectIfPresent(String objectKey) {
        if (objectKey != null && !objectKey.isBlank()) {
            audioStorageService.deleteIfExists(objectKey);
        }
    }

    private void updateCleanupStatus(Long interviewId, CleanupStatus status) {
        interviewRecordMapper.update(
                null,
                Wrappers.<InterviewRecord>lambdaUpdate()
                        .eq(InterviewRecord::getId, interviewId)
                        .eq(InterviewRecord::getDeleted, true)
                        .set(InterviewRecord::getCleanupStatus, status));
    }
}
