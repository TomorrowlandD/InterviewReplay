package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.CreateQaRequest;
import com.interviewreplay.entity.dto.QaDeleted;
import com.interviewreplay.entity.dto.QaFilter;
import com.interviewreplay.entity.dto.QaItem;
import com.interviewreplay.entity.dto.QaList;
import com.interviewreplay.entity.dto.UpdateQaRequest;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QaService {
    private final InterviewService interviewService;
    private final InterviewRecordMapper interviewRecordMapper;
    private final InterviewQaMapper interviewQaMapper;
    private final TranscriptSegmentMapper transcriptSegmentMapper;

    public QaService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            InterviewQaMapper interviewQaMapper,
            TranscriptSegmentMapper transcriptSegmentMapper) {
        this.interviewService = interviewService;
        this.interviewRecordMapper = interviewRecordMapper;
        this.interviewQaMapper = interviewQaMapper;
        this.transcriptSegmentMapper = transcriptSegmentMapper;
    }

    public QaList listQas(Long interviewId, QaFilter filter) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);

        LambdaQueryWrapper<InterviewQa> wrapper = Wrappers.<InterviewQa>lambdaQuery()
                .eq(InterviewQa::getInterviewId, interviewId);
        if (filter != null) {
            if (filter.category() != null) {
                wrapper.eq(InterviewQa::getCategory, filter.category());
            }
            if (Boolean.TRUE.equals(filter.starredOnly())) {
                wrapper.eq(InterviewQa::getIsStarred, true);
            }
            if (filter.masteryStatus() != null) {
                wrapper.eq(InterviewQa::getMasteryStatus, filter.masteryStatus());
            }
        }
        wrapper.orderByAsc(InterviewQa::getSortOrder)
                .orderByAsc(InterviewQa::getId);

        List<QaItem> items = interviewQaMapper.selectList(wrapper).stream()
                .map(this::toQaItem)
                .toList();

        return new QaList(
                items,
                record.getQaCount() == null ? 0 : record.getQaCount(),
                Boolean.TRUE.equals(record.getQaManuallyModified()));
    }

    @Transactional
    public QaItem createQa(Long interviewId, CreateQaRequest request) {
        interviewService.requireActiveInterview(interviewId);

        Integer startSeqId = request.startSeqId();
        Integer endSeqId = request.endSeqId();
        if (startSeqId != null && endSeqId != null && startSeqId > endSeqId) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }

        Long startMs = null;
        Long endMs = null;
        if (startSeqId != null) {
            TranscriptSegment startSeg = requireSegment(interviewId, startSeqId);
            startMs = startSeg.getStartMs();
        }
        if (endSeqId != null) {
            TranscriptSegment endSeg = requireSegment(interviewId, endSeqId);
            endMs = endSeg.getEndMs();
        }

        int nextSortOrder = nextSortOrder(interviewId);

        InterviewQa qa = new InterviewQa();
        qa.setInterviewId(interviewId);
        qa.setSortOrder(nextSortOrder);
        qa.setCategory(request.category());
        qa.setQuestion(request.question().trim());
        qa.setAnswerSummary(request.answerSummary());
        qa.setStartSeqId(startSeqId);
        qa.setEndSeqId(endSeqId);
        qa.setStartMs(startMs);
        qa.setEndMs(endMs);
        qa.setUserNotes(request.userNotes());
        qa.setUserReference(request.userReference());
        qa.setIsStarred(Boolean.TRUE.equals(request.isStarred()));
        qa.setMasteryStatus(request.masteryStatus() != null ? request.masteryStatus() : MasteryStatus.TODO);
        qa.setSource(QaSource.MANUAL);

        interviewQaMapper.insert(qa);
        syncQaCountAndMarkManuallyModified(interviewId);
        return toQaItem(qa);
    }

    @Transactional
    public QaItem updateQa(Long interviewId, Long qaId, UpdateQaRequest request) {
        interviewService.requireActiveInterview(interviewId);

        InterviewQa qa = interviewQaMapper.selectOne(
                Wrappers.<InterviewQa>lambdaQuery()
                        .eq(InterviewQa::getId, qaId)
                        .eq(InterviewQa::getInterviewId, interviewId));
        if (qa == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        if (request.category() != null) {
            qa.setCategory(request.category());
        }
        if (request.question() != null) {
            String trimmedQuestion = request.question().trim();
            if (trimmedQuestion.isEmpty()) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
            }
            qa.setQuestion(trimmedQuestion);
        }
        if (request.answerSummary() != null) {
            qa.setAnswerSummary(request.answerSummary());
        }
        if (request.userNotes() != null) {
            qa.setUserNotes(request.userNotes());
        }
        if (request.userReference() != null) {
            qa.setUserReference(request.userReference());
        }
        if (request.isStarred() != null) {
            qa.setIsStarred(request.isStarred());
        }
        if (request.masteryStatus() != null) {
            qa.setMasteryStatus(request.masteryStatus());
        }
        if (request.sortOrder() != null) {
            if (request.sortOrder() < 0) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
            }
            qa.setSortOrder(request.sortOrder());
        }

        interviewQaMapper.updateById(qa);
        markManuallyModified(interviewId);
        return toQaItem(qa);
    }

    @Transactional
    public QaDeleted deleteQa(Long interviewId, Long qaId) {
        interviewService.requireActiveInterview(interviewId);

        int deleted = interviewQaMapper.delete(
                Wrappers.<InterviewQa>lambdaQuery()
                        .eq(InterviewQa::getId, qaId)
                        .eq(InterviewQa::getInterviewId, interviewId));
        if (deleted == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        int qaCount = syncQaCountAndMarkManuallyModified(interviewId);
        return new QaDeleted(true, qaCount);
    }

    private TranscriptSegment requireSegment(Long interviewId, Integer seqId) {
        TranscriptSegment segment = transcriptSegmentMapper.selectOne(
                Wrappers.<TranscriptSegment>lambdaQuery()
                        .eq(TranscriptSegment::getInterviewId, interviewId)
                        .eq(TranscriptSegment::getSeqId, seqId));
        if (segment == null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        return segment;
    }

    private int nextSortOrder(Long interviewId) {
        InterviewQa last = interviewQaMapper.selectOne(
                Wrappers.<InterviewQa>lambdaQuery()
                        .eq(InterviewQa::getInterviewId, interviewId)
                        .orderByDesc(InterviewQa::getSortOrder)
                        .last("LIMIT 1"));
        return last == null || last.getSortOrder() == null ? 1 : last.getSortOrder() + 1;
    }

    private int syncQaCountAndMarkManuallyModified(Long interviewId) {
        Long count = interviewQaMapper.selectCount(
                Wrappers.<InterviewQa>lambdaQuery()
                        .eq(InterviewQa::getInterviewId, interviewId));
        int qaCount = count == null ? 0 : Math.toIntExact(count);
        interviewRecordMapper.update(
                null,
                Wrappers.<InterviewRecord>lambdaUpdate()
                        .eq(InterviewRecord::getId, interviewId)
                        .eq(InterviewRecord::getDeleted, false)
                        .set(InterviewRecord::getQaCount, qaCount)
                        .set(InterviewRecord::getQaManuallyModified, true));
        return qaCount;
    }

    private void markManuallyModified(Long interviewId) {
        interviewRecordMapper.update(
                null,
                Wrappers.<InterviewRecord>lambdaUpdate()
                        .eq(InterviewRecord::getId, interviewId)
                        .eq(InterviewRecord::getDeleted, false)
                        .set(InterviewRecord::getQaManuallyModified, true));
    }

    private QaItem toQaItem(InterviewQa qa) {
        return new QaItem(
                qa.getId(),
                qa.getSortOrder() == null ? 0 : qa.getSortOrder(),
                qa.getCategory(),
                qa.getQuestion(),
                qa.getAnswerSummary(),
                qa.getStartSeqId(),
                qa.getEndSeqId(),
                qa.getStartMs(),
                qa.getEndMs(),
                qa.getUserNotes(),
                qa.getUserReference(),
                Boolean.TRUE.equals(qa.getIsStarred()),
                qa.getMasteryStatus(),
                qa.getSource(),
                qa.getUpdatedAt());
    }
}
