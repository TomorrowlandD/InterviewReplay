package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.CleanupStatus;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.CreateInterviewRequest;
import com.interviewreplay.entity.dto.InterviewCreated;
import com.interviewreplay.entity.dto.InterviewDeleted;
import com.interviewreplay.entity.dto.InterviewDetail;
import com.interviewreplay.entity.dto.InterviewQuery;
import com.interviewreplay.entity.dto.InterviewSummary;
import com.interviewreplay.entity.dto.PageResult;
import com.interviewreplay.entity.dto.UpdateInterviewRequest;
import com.interviewreplay.mapper.InterviewRecordMapper;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InterviewService {
    public static final long DEFAULT_USER_ID = 1L;

    private final InterviewRecordMapper interviewRecordMapper;
    private final InterviewCleanupService interviewCleanupService;

    public InterviewService(
            InterviewRecordMapper interviewRecordMapper,
            InterviewCleanupService interviewCleanupService) {
        this.interviewRecordMapper = interviewRecordMapper;
        this.interviewCleanupService = interviewCleanupService;
    }

    public PageResult<InterviewSummary> listInterviews(InterviewQuery query) {
        InterviewQuery effective = query == null ? new InterviewQuery(null, null, null, 1, 20) : query;
        LambdaQueryWrapper<InterviewRecord> wrapper = Wrappers.<InterviewRecord>lambdaQuery()
                .eq(InterviewRecord::getUserId, DEFAULT_USER_ID)
                .eq(InterviewRecord::getDeleted, false);

        if (effective.keyword() != null && !effective.keyword().isBlank()) {
            String trimmed = effective.keyword().trim();
            wrapper.and(w -> w.like(InterviewRecord::getCompany, trimmed)
                    .or()
                    .like(InterviewRecord::getPosition, trimmed)
                    .or()
                    .like(InterviewRecord::getRoundName, trimmed));
        }
        if (effective.interviewType() != null) {
            wrapper.eq(InterviewRecord::getInterviewType, effective.interviewType());
        }
        if (effective.resultStatus() != null) {
            wrapper.eq(InterviewRecord::getResultStatus, effective.resultStatus());
        }
        if (effective.analysisStatus() != null) {
            wrapper.eq(InterviewRecord::getAnalysisStatus, effective.analysisStatus());
        }
        wrapper.orderByDesc(InterviewRecord::getInterviewTime)
                .orderByDesc(InterviewRecord::getId);

        Page<InterviewRecord> page = interviewRecordMapper.selectPage(
                new Page<>(effective.page(), effective.size()), wrapper);
        List<InterviewSummary> items = page.getRecords().stream()
                .map(this::toSummary)
                .toList();
        return new PageResult<>(items, page.getTotal(), effective.page(), effective.size());
    }

    @Transactional
    public InterviewCreated createInterview(CreateInterviewRequest request) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(DEFAULT_USER_ID);
        record.setCompany(request.company().trim());
        record.setPosition(request.position().trim());
        record.setRoundName(request.roundName().trim());
        record.setInterviewType(InterviewType.orDefault(request.interviewType()));
        record.setExpectedSpeakerCount(request.expectedSpeakerCount());
        record.setInterviewTime(request.interviewTime());
        record.setResultStatus(request.resultStatus() != null ? request.resultStatus() : ResultStatus.PENDING);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        record.setTranscriptVersion(0);
        record.setQaManuallyModified(false);
        record.setQaCount(0);
        record.setDeleted(false);
        record.setCleanupStatus(CleanupStatus.NONE);

        interviewRecordMapper.insert(record);
        return new InterviewCreated(record.getId());
    }

    public InterviewDetail getInterviewDetail(Long id) {
        InterviewRecord record = requireActiveInterview(id);
        return toDetail(record);
    }

    @Transactional
    public InterviewDetail updateInterview(Long id, UpdateInterviewRequest request) {
        InterviewRecord existing = requireActiveInterview(id);

        LambdaUpdateWrapper<InterviewRecord> update = Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, id)
                .eq(InterviewRecord::getDeleted, false);

        boolean hasUpdate = false;
        if (request.company() != null) {
            String company = requireNonBlank(request.company());
            update.set(InterviewRecord::getCompany, company);
            existing.setCompany(company);
            hasUpdate = true;
        }
        if (request.position() != null) {
            String position = requireNonBlank(request.position());
            update.set(InterviewRecord::getPosition, position);
            existing.setPosition(position);
            hasUpdate = true;
        }
        if (request.roundName() != null) {
            String roundName = requireNonBlank(request.roundName());
            update.set(InterviewRecord::getRoundName, roundName);
            existing.setRoundName(roundName);
            hasUpdate = true;
        }
        if (request.interviewTime() != null) {
            update.set(InterviewRecord::getInterviewTime, request.interviewTime());
            existing.setInterviewTime(request.interviewTime());
            hasUpdate = true;
        }
        if (request.resultStatus() != null) {
            update.set(InterviewRecord::getResultStatus, request.resultStatus());
            existing.setResultStatus(request.resultStatus());
            hasUpdate = true;
        }
        if (request.summaryNotes() != null) {
            update.set(InterviewRecord::getSummaryNotes, request.summaryNotes());
            existing.setSummaryNotes(request.summaryNotes());
            hasUpdate = true;
        }

        if (hasUpdate) {
            int updated = interviewRecordMapper.update(null, update);
            if (updated == 0) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
        }
        return toDetail(existing);
    }

    public InterviewDeleted deleteInterview(Long id) {
        InterviewRecord deletedRecord = interviewCleanupService.markDeletedAndCancelJobs(id);
        interviewCleanupService.cleanupDeletedInterview(deletedRecord);
        return new InterviewDeleted(true);
    }

    public InterviewRecord requireActiveInterview(Long id) {
        InterviewRecord record = interviewRecordMapper.selectOne(
                Wrappers.<InterviewRecord>lambdaQuery()
                        .eq(InterviewRecord::getId, id)
                        .eq(InterviewRecord::getDeleted, false));
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return record;
    }

    public static boolean isTranscriptStale(Integer transcriptVersion, Integer qaSourceVersion) {
        int currentVersion = transcriptVersion == null ? 0 : transcriptVersion;
        return qaSourceVersion != null && !Objects.equals(qaSourceVersion, currentVersion);
    }

    public static Map<String, String> normalizeSpeakerMapping(Map<String, String> mapping) {
        return mapping == null ? Collections.emptyMap() : mapping;
    }

    private InterviewSummary toSummary(InterviewRecord record) {
        return new InterviewSummary(
                record.getId(),
                record.getCompany(),
                record.getPosition(),
                record.getRoundName(),
                InterviewType.orDefault(record.getInterviewType()),
                record.getExpectedSpeakerCount(),
                record.getInterviewTime(),
                record.getResultStatus(),
                record.getAnalysisStatus(),
                record.getLastErrorMessage(),
                record.getAudioDurationMs(),
                record.getQaCount() == null ? 0 : record.getQaCount(),
                record.getCreatedAt());
    }

    private InterviewDetail toDetail(InterviewRecord record) {
        int transcriptVersion = record.getTranscriptVersion() == null ? 0 : record.getTranscriptVersion();
        Integer qaSourceVersion = record.getQaSourceVersion();
        boolean hasAudio = hasText(record.getOriginalAudioKey()) || hasText(record.getNormalizedAudioKey());
        return new InterviewDetail(
                record.getId(),
                record.getCompany(),
                record.getPosition(),
                record.getRoundName(),
                InterviewType.orDefault(record.getInterviewType()),
                record.getExpectedSpeakerCount(),
                record.getInterviewTime(),
                record.getResultStatus(),
                record.getAnalysisStatus(),
                record.getLastErrorMessage(),
                hasAudio,
                record.getAudioDurationMs(),
                record.getAudioFileSize(),
                normalizeSpeakerMapping(record.getSpeakerMappingJson()),
                transcriptVersion,
                qaSourceVersion,
                isTranscriptStale(transcriptVersion, qaSourceVersion),
                Boolean.TRUE.equals(record.getQaManuallyModified()),
                record.getQaCount() == null ? 0 : record.getQaCount(),
                record.getSummaryNotes(),
                record.getCreatedAt(),
                record.getUpdatedAt());
    }

    private String requireNonBlank(String value) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        return trimmed;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
