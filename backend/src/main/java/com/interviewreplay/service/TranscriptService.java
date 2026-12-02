package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SaveTranscriptRequest;
import com.interviewreplay.entity.dto.SegmentUpdate;
import com.interviewreplay.entity.dto.SegmentView;
import com.interviewreplay.entity.dto.TranscriptSaved;
import com.interviewreplay.entity.dto.TranscriptView;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TranscriptService {
    private static final String JACKSON_TYPE_HANDLER_MAPPING =
            "typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler";

    private final InterviewService interviewService;
    private final InterviewRecordMapper interviewRecordMapper;
    private final TranscriptSegmentMapper transcriptSegmentMapper;

    public TranscriptService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            TranscriptSegmentMapper transcriptSegmentMapper) {
        this.interviewService = interviewService;
        this.interviewRecordMapper = interviewRecordMapper;
        this.transcriptSegmentMapper = transcriptSegmentMapper;
    }

    public TranscriptView getTranscript(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        List<TranscriptSegment> segments = transcriptSegmentMapper.selectList(
                Wrappers.<TranscriptSegment>lambdaQuery()
                        .eq(TranscriptSegment::getInterviewId, interviewId)
                        .orderByAsc(TranscriptSegment::getSeqId));

        int transcriptVersion = record.getTranscriptVersion() == null ? 0 : record.getTranscriptVersion();
        Integer qaSourceVersion = record.getQaSourceVersion();
        List<SegmentView> views = segments.stream()
                .map(this::toSegmentView)
                .toList();

        return new TranscriptView(
                InterviewService.normalizeSpeakerMapping(record.getSpeakerMappingJson()),
                transcriptVersion,
                qaSourceVersion,
                InterviewService.isTranscriptStale(transcriptVersion, qaSourceVersion),
                views);
    }

    @Transactional
    public TranscriptSaved saveTranscript(Long interviewId, SaveTranscriptRequest request) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);

        int currentVersion = record.getTranscriptVersion() == null ? 0 : record.getTranscriptVersion();
        Integer qaSourceVersion = record.getQaSourceVersion();

        Map<String, String> existingMapping = InterviewService.normalizeSpeakerMapping(record.getSpeakerMappingJson());
        Map<String, String> incomingMapping = request.speakerMapping();
        boolean mappingChanged = false;
        if (incomingMapping != null) {
            validateSpeakerMapping(incomingMapping);
            mappingChanged = !Objects.equals(existingMapping, incomingMapping);
        }

        int updatedCount = 0;
        List<SegmentUpdate> updates = request.updates();
        if (updates != null && !updates.isEmpty()) {
            updatedCount = applySegmentUpdates(interviewId, updates);
        }

        if (!mappingChanged && updatedCount == 0) {
            return new TranscriptSaved(
                    currentVersion,
                    qaSourceVersion,
                    InterviewService.isTranscriptStale(currentVersion, qaSourceVersion),
                    0);
        }

        LambdaUpdateWrapper<InterviewRecord> recordUpdate = Wrappers.<InterviewRecord>lambdaUpdate()
                .eq(InterviewRecord::getId, interviewId)
                .eq(InterviewRecord::getDeleted, false)
                .setSql("transcript_version = transcript_version + 1");
        if (mappingChanged) {
            recordUpdate.set(InterviewRecord::getSpeakerMappingJson, incomingMapping, JACKSON_TYPE_HANDLER_MAPPING);
        }

        int rows = interviewRecordMapper.update(null, recordUpdate);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        int newVersion = currentVersion + 1;
        return new TranscriptSaved(
                newVersion,
                qaSourceVersion,
                InterviewService.isTranscriptStale(newVersion, qaSourceVersion),
                updatedCount);
    }

    private int applySegmentUpdates(Long interviewId, List<SegmentUpdate> updates) {
        List<Integer> seqIds = updates.stream()
                .map(SegmentUpdate::seqId)
                .distinct()
                .toList();

        List<TranscriptSegment> existingSegments = transcriptSegmentMapper.selectList(
                Wrappers.<TranscriptSegment>lambdaQuery()
                        .eq(TranscriptSegment::getInterviewId, interviewId)
                        .in(TranscriptSegment::getSeqId, seqIds));

        Map<Integer, TranscriptSegment> segmentMap = new HashMap<>();
        for (TranscriptSegment segment : existingSegments) {
            segmentMap.put(segment.getSeqId(), segment);
        }
        if (segmentMap.size() != seqIds.size()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }

        Map<Integer, PendingSegmentChange> mergedChanges = new LinkedHashMap<>();
        for (SegmentUpdate update : updates) {
            TranscriptSegment original = segmentMap.get(update.seqId());
            PendingSegmentChange current = mergedChanges.computeIfAbsent(
                    update.seqId(),
                    k -> new PendingSegmentChange(original.getSpeakerId(), original.getEditedText()));

            if (update.speakerId() != null) {
                String trimmedSpeaker = update.speakerId().trim();
                if (trimmedSpeaker.isEmpty()) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
                }
                current.speakerId = trimmedSpeaker;
            }
            if (update.editedText() != null) {
                current.editedText = update.editedText();
            }
        }

        int updatedCount = 0;
        for (Map.Entry<Integer, PendingSegmentChange> entry : mergedChanges.entrySet()) {
            TranscriptSegment original = segmentMap.get(entry.getKey());
            PendingSegmentChange change = entry.getValue();
            boolean changed = !Objects.equals(original.getSpeakerId(), change.speakerId)
                    || !Objects.equals(original.getEditedText(), change.editedText);
            if (!changed) {
                continue;
            }

            transcriptSegmentMapper.update(
                    null,
                    Wrappers.<TranscriptSegment>lambdaUpdate()
                            .eq(TranscriptSegment::getId, original.getId())
                            .eq(TranscriptSegment::getInterviewId, interviewId)
                            .set(TranscriptSegment::getSpeakerId, change.speakerId)
                            .set(TranscriptSegment::getEditedText, change.editedText)
                            .set(TranscriptSegment::getEditSource, EditSource.MANUAL));
            updatedCount++;
        }
        return updatedCount;
    }

    private void validateSpeakerMapping(Map<String, String> mapping) {
        for (Map.Entry<String, String> entry : mapping.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
            }
        }
    }

    private SegmentView toSegmentView(TranscriptSegment segment) {
        return new SegmentView(
                segment.getSeqId(),
                segment.getStartMs(),
                segment.getEndMs(),
                segment.getRawSpeakerId(),
                segment.getSpeakerId(),
                segment.getEditedText(),
                segment.getEditSource());
    }

    private static final class PendingSegmentChange {
        private String speakerId;
        private String editedText;

        private PendingSegmentChange(String speakerId, String editedText) {
            this.speakerId = speakerId;
            this.editedText = editedText;
        }
    }
}
