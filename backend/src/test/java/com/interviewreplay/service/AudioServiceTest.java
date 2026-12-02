package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

@ExtendWith(MockitoExtension.class)
class AudioServiceTest {
    @Mock
    private InterviewService interviewService;
    @Mock
    private InterviewRecordMapper interviewRecordMapper;
    @Mock
    private AudioStorageService audioStorageService;
    @Mock
    private AnalysisDispatcher analysisDispatcher;

    private OssProperties ossProperties;
    private AudioService audioService;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
    }

    @BeforeEach
    void setUp() {
        ossProperties = new OssProperties();
        ossProperties.setSignedUrlTtl(Duration.ofMinutes(30));
        audioService = new AudioService(
                interviewService,
                interviewRecordMapper,
                audioStorageService,
                analysisDispatcher,
                ossProperties);
    }

    @Test
    void uploadAudioValidatesExtensionAndSizeLimit() {
        MockMultipartFile emptyFile = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[0]);
        assertThatThrownBy(() -> audioService.uploadAudio(1L, emptyFile))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        MockMultipartFile badExt = new MockMultipartFile("file", "notes.txt", "text/plain", "hello".getBytes());
        assertThatThrownBy(() -> audioService.uploadAudio(1L, badExt))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        MultipartFile oversized = mock(MultipartFile.class);
        when(oversized.isEmpty()).thenReturn(false);
        when(oversized.getSize()).thenReturn(AudioService.MAX_AUDIO_FILE_SIZE + 1);
        assertThatThrownBy(() -> audioService.uploadAudio(1L, oversized))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        verify(audioStorageService, never()).upload(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void uploadAudioUploadsToOssAndDispatchesJob() {
        InterviewRecord record = new InterviewRecord();
        record.setId(7L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(7L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(7L)).thenReturn(55L);

        MockMultipartFile file = new MockMultipartFile("file", "Interview.M4A", "audio/mp4", new byte[] {1, 2, 3, 4});
        JobAccepted accepted = audioService.uploadAudio(7L, file);

        assertThat(accepted.jobId()).isEqualTo(55L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(audioStorageService).upload(keyCaptor.capture(), any(InputStream.class), eq(4L), eq("audio/mp4"));
        assertThat(keyCaptor.getValue()).startsWith("interviews/7/original/").endsWith(".m4a");
        verify(analysisDispatcher).dispatchTranscribeAndProofread(7L);
    }

    @Test
    void uploadAudioRejectsNonPendingInterviewWithConflict() {
        InterviewRecord record = new InterviewRecord();
        record.setId(8L);
        record.setAnalysisStatus(AnalysisStatus.TRANSCRIBING);
        when(interviewService.requireActiveInterview(8L)).thenReturn(record);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2});
        assertThatThrownBy(() -> audioService.uploadAudio(8L, file))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void uploadAudioCleansUpOssObjectWhenConcurrentUpdateFails() {
        InterviewRecord record = new InterviewRecord();
        record.setId(9L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewService.requireActiveInterview(9L)).thenReturn(record);
        when(interviewRecordMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(0);

        MockMultipartFile file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[] {1, 2});
        assertThatThrownBy(() -> audioService.uploadAudio(9L, file))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        verify(audioStorageService).deleteIfExists(anyString());
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(anyLong());
    }

    @Test
    void getAudioUrlPrefersNormalizedKeyAndFallsBackToOriginal() {
        InterviewRecord record = new InterviewRecord();
        record.setId(10L);
        record.setOriginalAudioKey("interviews/10/original/raw.m4a");
        record.setNormalizedAudioKey("interviews/10/normalized/mono.mp3");
        when(interviewService.requireActiveInterview(10L)).thenReturn(record);
        PresignedUrlResult expected = new PresignedUrlResult(
                "https://oss.example/mono.mp3", OffsetDateTime.parse("2026-12-02T20:00:00+08:00"));
        when(audioStorageService.generatePresignedUrl("interviews/10/normalized/mono.mp3", Duration.ofMinutes(30)))
                .thenReturn(expected);

        PresignedUrlResult result = audioService.getAudioUrl(10L);
        assertThat(result).isEqualTo(expected);

        record.setNormalizedAudioKey(null);
        when(audioStorageService.generatePresignedUrl("interviews/10/original/raw.m4a", Duration.ofMinutes(30)))
                .thenReturn(expected);
        assertThat(audioService.getAudioUrl(10L)).isEqualTo(expected);

        record.setOriginalAudioKey(null);
        assertThatThrownBy(() -> audioService.getAudioUrl(10L))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }
}
