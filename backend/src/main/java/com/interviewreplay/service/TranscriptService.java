package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.SegmentStatus;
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

    public static boolean isActive(TranscriptSegment segment) {
        return segment != null
                && (segment.getStatus() == null || segment.getStatus() == SegmentStatus.ACTIVE);
    }

    /**
     * Computes effective endMs for each segment by taking max(self.endMs, mergedChildren.endMs).
     */
    public static Map<Integer, Long> computeEffectiveEndMsMap(List<TranscriptSegment> segments) {
        Map<Integer, Long> effectiveEndMs = new HashMap<>();
        if (segments == null) {
            return effectiveEndMs;
        }
        for (TranscriptSegment seg : segments) {
            if (seg.getSeqId() != null && seg.getEndMs() != null) {
                effectiveEndMs.put(seg.getSeqId(), seg.getEndMs());
            }
        }
        for (TranscriptSegment seg : segments) {
            if (seg.getStatus() == SegmentStatus.MERGED
                    && seg.getMergedIntoSeqId() != null
                    && seg.getEndMs() != null) {
                effectiveEndMs.merge(seg.getMergedIntoSeqId(), seg.getEndMs(), Math::max);
            }
        }
        return effectiveEndMs;
    }

    public TranscriptView getTranscript(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        List<TranscriptSegment> segments = transcriptSegmentMapper.selectList(
                Wrappers.<TranscriptSegment>lambdaQuery()
                        .eq(TranscriptSegment::getInterviewId, interviewId)
                        .orderByAsc(TranscriptSegment::getSeqId));

        Map<Integer, Long> effectiveEndMsMap = computeEffectiveEndMsMap(segments);
        int transcriptVersion = record.getTranscriptVersion() == null ? 0 : record.getTranscriptVersion();
        Integer qaSourceVersion = record.getQaSourceVersion();
        List<SegmentView> views = segments.stream()
                .map(seg -> toSegmentView(seg, effectiveEndMsMap))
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

        List<Integer> mergeTargets = updates.stream()
                .map(SegmentUpdate::mergedIntoSeqId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        List<Integer> allNeededSeqIds = java.util.stream.Stream.concat(seqIds.stream(), mergeTargets.stream())
                .distinct()
                .toList();

        List<TranscriptSegment> existingSegments = transcriptSegmentMapper.selectList(
                Wrappers.<TranscriptSegment>lambdaQuery()
                        .eq(TranscriptSegment::getInterviewId, interviewId)
                        .in(TranscriptSegment::getSeqId, allNeededSeqIds));

        Map<Integer, TranscriptSegment> segmentMap = new HashMap<>();
        for (TranscriptSegment segment : existingSegments) {
            segmentMap.put(segment.getSeqId(), segment);
        }
        if (segmentMap.size() != allNeededSeqIds.size()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }

        Map<Integer, PendingSegmentChange> mergedChanges = new LinkedHashMap<>();
        for (SegmentUpdate update : updates) {
            TranscriptSegment original = segmentMap.get(update.seqId());
            SegmentStatus origStatus = original.getStatus() == null ? SegmentStatus.ACTIVE : original.getStatus();
            PendingSegmentChange current = mergedChanges.computeIfAbsent(
                    update.seqId(),
                    k -> new PendingSegmentChange(
                            original.getSpeakerId(),
                            original.getEditedText(),
                            origStatus,
                            original.getMergedIntoSeqId()));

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
            if (update.status() != null) {
                current.status = update.status();
                if (update.status() == SegmentStatus.MERGED) {
                    current.mergedIntoSeqId = update.mergedIntoSeqId();
                } else {
                    current.mergedIntoSeqId = null;
                }
            } else if (update.mergedIntoSeqId() != null) {
                current.status = SegmentStatus.MERGED;
                current.mergedIntoSeqId = update.mergedIntoSeqId();
            }
        }

        // Validate merge targets after applying all status transitions in this batch.
        for (Map.Entry<Integer, PendingSegmentChange> entry : mergedChanges.entrySet()) {
            Integer seqId = entry.getKey();
            PendingSegmentChange change = entry.getValue();
            if (change.status == SegmentStatus.MERGED) {
                Integer targetSeqId = change.mergedIntoSeqId;
                if (targetSeqId == null || Objects.equals(targetSeqId, seqId)) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
                }
                PendingSegmentChange targetPending = mergedChanges.get(targetSeqId);
                SegmentStatus targetFinalStatus;
                if (targetPending != null) {
                    targetFinalStatus = targetPending.status;
                } else {
                    TranscriptSegment targetSeg = segmentMap.get(targetSeqId);
                    targetFinalStatus = targetSeg.getStatus() == null ? SegmentStatus.ACTIVE : targetSeg.getStatus();
                }
                if (targetFinalStatus != SegmentStatus.ACTIVE) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
                }
            }
        }

        int updatedCount = 0;
        for (Map.Entry<Integer, PendingSegmentChange> entry : mergedChanges.entrySet()) {
            Integer seqId = entry.getKey();
            TranscriptSegment original = segmentMap.get(seqId);
            SegmentStatus origStatus = original.getStatus() == null ? SegmentStatus.ACTIVE : original.getStatus();
            PendingSegmentChange change = entry.getValue();
            boolean changed = !Objects.equals(original.getSpeakerId(), change.speakerId)
                    || !Objects.equals(original.getEditedText(), change.editedText)
                    || origStatus != change.status
                    || !Objects.equals(original.getMergedIntoSeqId(), change.mergedIntoSeqId);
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
                            .set(TranscriptSegment::getStatus, change.status)
                            .set(TranscriptSegment::getMergedIntoSeqId, change.mergedIntoSeqId)
                            .set(TranscriptSegment::getEditSource, EditSource.MANUAL));

            // Keep merge graph single-hop: repoint any existing merged children of this segment to the new target.
            if (change.status == SegmentStatus.MERGED && change.mergedIntoSeqId != null) {
                transcriptSegmentMapper.update(
                        null,
                        Wrappers.<TranscriptSegment>lambdaUpdate()
                                .eq(TranscriptSegment::getInterviewId, interviewId)
                                .eq(TranscriptSegment::getStatus, SegmentStatus.MERGED)
                                .eq(TranscriptSegment::getMergedIntoSeqId, seqId)
                                .set(TranscriptSegment::getMergedIntoSeqId, change.mergedIntoSeqId));
            }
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

    private SegmentView toSegmentView(TranscriptSegment segment, Map<Integer, Long> effectiveEndMsMap) {
        SegmentStatus status = segment.getStatus() == null ? SegmentStatus.ACTIVE : segment.getStatus();
        long endMs = status == SegmentStatus.ACTIVE
                ? effectiveEndMsMap.getOrDefault(segment.getSeqId(), segment.getEndMs())
                : segment.getEndMs();
        return new SegmentView(
                segment.getSeqId(),
                segment.getStartMs(),
                endMs,
                segment.getRawSpeakerId(),
                segment.getSpeakerId(),
                segment.getRawText(),
                segment.getEditedText(),
                segment.getEditSource(),
                status,
                segment.getMergedIntoSeqId());
    }

    private static final class PendingSegmentChange {
        private String speakerId;
        private String editedText;
        private SegmentStatus status;
        private Integer mergedIntoSeqId;

        private PendingSegmentChange(
                String speakerId,
                String editedText,
                SegmentStatus status,
                Integer mergedIntoSeqId) {
            this.speakerId = speakerId;
            this.editedText = editedText;
            this.status = status;
            this.mergedIntoSeqId = mergedIntoSeqId;
        }
    }
}
