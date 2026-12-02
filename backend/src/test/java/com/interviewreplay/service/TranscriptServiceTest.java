package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SaveTranscriptRequest;
import com.interviewreplay.entity.dto.SegmentUpdate;
import com.interviewreplay.entity.dto.TranscriptSaved;
import com.interviewreplay.entity.dto.TranscriptView;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TranscriptServiceTest {
    @Mock
    private InterviewService interviewService;
    @Mock
    private InterviewRecordMapper interviewRecordMapper;
    @Mock
    private TranscriptSegmentMapper transcriptSegmentMapper;

    private TranscriptService transcriptService;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, TranscriptSegment.class);
    }

    @BeforeEach
    void setUp() {
        transcriptService = new TranscriptService(interviewService, interviewRecordMapper, transcriptSegmentMapper);
    }

    @Test
    void getTranscriptReturnsOrderedSegmentsAndStaleFlag() {
        InterviewRecord record = activeRecord(1L, 2, 1, Map.of("0", "面试官", "1", "候选人"));
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        TranscriptSegment seg = segment(10L, 1L, 1, "0", "你好", EditSource.AI);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seg));

        TranscriptView view = transcriptService.getTranscript(1L);

        assertThat(view.transcriptVersion()).isEqualTo(2);
        assertThat(view.qaSourceVersion()).isEqualTo(1);
        assertThat(view.transcriptStale()).isTrue();
        assertThat(view.speakerMapping()).containsEntry("0", "面试官");
        assertThat(view.segments()).hasSize(1);
        assertThat(view.segments().get(0).seqId()).isEqualTo(1);
    }

    @Test
    void saveTranscriptWithNoEffectiveChangeDoesNotIncrementVersionOrTouchSegments() {
        Map<String, String> existingMapping = Map.of("0", "面试官", "1", "候选人");
        InterviewRecord record = activeRecord(1L, 2, 2, existingMapping);
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);

        TranscriptSegment seg = segment(10L, 1L, 1, "0", "原文本", EditSource.AI);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seg));

        TranscriptSaved saved = transcriptService.saveTranscript(
                1L,
                new SaveTranscriptRequest(
                        Map.of("0", "面试官", "1", "候选人"),
                        List.of(new SegmentUpdate(1, "0", "原文本"))));

        assertThat(saved.transcriptVersion()).isEqualTo(2);
        assertThat(saved.transcriptStale()).isFalse();
        assertThat(saved.updatedCount()).isEqualTo(0);
        verify(transcriptSegmentMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(interviewRecordMapper, never()).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void saveTranscriptUpdatesChangedSegmentsToManualAndIncrementsVersion() {
        InterviewRecord record = activeRecord(1L, 1, 1, Map.of("0", "面试官"));
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);

        TranscriptSegment seg1 = segment(10L, 1L, 1, "0", "Redis 缓存", EditSource.AI);
        TranscriptSegment seg2 = segment(11L, 1L, 2, "1", "未改动的句子", EditSource.RAW);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seg1, seg2));
        when(transcriptSegmentMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        TranscriptSaved saved = transcriptService.saveTranscript(
                1L,
                new SaveTranscriptRequest(
                        null,
                        List.of(
                                new SegmentUpdate(1, "0", "Redis 缓存穿透"),
                                new SegmentUpdate(2, "1", "未改动的句子"))));

        assertThat(saved.transcriptVersion()).isEqualTo(2);
        assertThat(saved.qaSourceVersion()).isEqualTo(1);
        assertThat(saved.transcriptStale()).isTrue();
        assertThat(saved.updatedCount()).isEqualTo(1);
        verify(transcriptSegmentMapper, times(1)).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(interviewRecordMapper, times(1)).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void saveTranscriptWithOnlySpeakerMappingChangeIncrementsVersion() {
        InterviewRecord record = activeRecord(1L, 1, null, Map.of("0", "说话人0"));
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        TranscriptSaved saved = transcriptService.saveTranscript(
                1L, new SaveTranscriptRequest(Map.of("0", "面试官", "1", "候选人"), List.of()));

        assertThat(saved.transcriptVersion()).isEqualTo(2);
        assertThat(saved.transcriptStale()).isFalse();
        assertThat(saved.updatedCount()).isEqualTo(0);
        verify(interviewRecordMapper, times(1)).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void saveTranscriptRejectsUnknownSeqId() {
        InterviewRecord record = activeRecord(1L, 1, 1, Map.of());
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        assertThatThrownBy(() -> transcriptService.saveTranscript(
                1L, new SaveTranscriptRequest(null, List.of(new SegmentUpdate(99, "1", "abc")))))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);
    }

    @Test
    void saveTranscriptSupportsMergeAndEffectiveEndTimeComputation() {
        InterviewRecord record = activeRecord(1L, 1, 1, Map.of("0", "面试官"));
        TranscriptSegment seg1 = segment(10L, 1L, 1, "0", "前半句", EditSource.RAW);
        seg1.setStartMs(0L);
        seg1.setEndMs(5000L);
        TranscriptSegment seg2 = segment(11L, 1L, 2, "0", "后半句", EditSource.RAW);
        seg2.setStartMs(5000L);
        seg2.setEndMs(10000L);

        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seg1, seg2));
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);

        TranscriptSaved saved = transcriptService.saveTranscript(
                1L,
                new SaveTranscriptRequest(
                        null,
                        List.of(
                                new SegmentUpdate(1, "0", "前半句后半句", SegmentStatus.ACTIVE, null),
                                new SegmentUpdate(2, "0", "后半句", SegmentStatus.MERGED, 1))));

        assertThat(saved.transcriptVersion()).isEqualTo(2);
        assertThat(saved.transcriptStale()).isTrue();
        assertThat(saved.updatedCount()).isEqualTo(2);

        // Verify effective endMs for merged segments
        seg1.setEditedText("前半句后半句");
        seg2.setStatus(SegmentStatus.MERGED);
        seg2.setMergedIntoSeqId(1);
        TranscriptView view = transcriptService.getTranscript(1L);
        assertThat(view.segments().get(0).endMs()).isEqualTo(10000L);
        assertThat(view.segments().get(1).status()).isEqualTo(SegmentStatus.MERGED);
        assertThat(view.segments().get(1).mergedIntoSeqId()).isEqualTo(1);
    }

    @Test
    void saveTranscriptRejectsMergingIntoDeletedOrSelf() {
        InterviewRecord record = activeRecord(1L, 1, 1, Map.of());
        TranscriptSegment seg1 = segment(10L, 1L, 1, "0", "句1", EditSource.RAW);
        when(interviewService.requireActiveInterview(1L)).thenReturn(record);
        when(transcriptSegmentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(seg1));

        assertThatThrownBy(() -> transcriptService.saveTranscript(
                1L,
                new SaveTranscriptRequest(
                        null,
                        List.of(new SegmentUpdate(1, "0", "句1", SegmentStatus.MERGED, 1)))))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);
    }

    private InterviewRecord activeRecord(Long id, int version, Integer qaSourceVersion, Map<String, String> mapping) {
        InterviewRecord record = new InterviewRecord();
        record.setId(id);
        record.setTranscriptVersion(version);
        record.setQaSourceVersion(qaSourceVersion);
        record.setSpeakerMappingJson(mapping);
        record.setDeleted(false);
        return record;
    }

    private TranscriptSegment segment(
            Long id, Long interviewId, int seqId, String speakerId, String text, EditSource editSource) {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setId(id);
        seg.setInterviewId(interviewId);
        seg.setSeqId(seqId);
        seg.setStartMs(seqId * 1000L);
        seg.setEndMs(seqId * 1000L + 800L);
        seg.setRawSpeakerId(speakerId);
        seg.setSpeakerId(speakerId);
        seg.setRawText(text);
        seg.setEditedText(text);
        seg.setEditSource(editSource);
        return seg;
    }
}
