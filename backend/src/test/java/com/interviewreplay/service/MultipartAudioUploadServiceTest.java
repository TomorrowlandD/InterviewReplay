package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.MultipartInitRequest;
import com.interviewreplay.entity.dto.MultipartInitResponse;
import com.interviewreplay.entity.dto.SignPartsRequest;
import com.interviewreplay.entity.dto.SignPartsResponse;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.integration.storage.UploadedPartInfo;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class MultipartAudioUploadServiceTest {
    private static final String VALID_MD5 = "d41d8cd98f00b204e9800998ecf8427e";
    private static final int PART_SIZE = 5 * 1024 * 1024;

    private InterviewService interviewService;
    private InterviewRecordMapper interviewRecordMapper;
    private AnalysisJobMapper analysisJobMapper;
    private AudioUploadSessionMapper sessionMapper;
    private AudioStorageService audioStorageService;
    private AnalysisDispatcher analysisDispatcher;
    private OssProperties ossProperties;
    private MultipartAudioUploadService service;

    @BeforeAll
    static void initMybatisLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
    }

    @BeforeEach
    void setUp() {
        interviewService = mock(InterviewService.class);
        interviewRecordMapper = mock(InterviewRecordMapper.class);
        analysisJobMapper = mock(AnalysisJobMapper.class);
        sessionMapper = mock(AudioUploadSessionMapper.class);
        audioStorageService = mock(AudioStorageService.class);
        analysisDispatcher = mock(AnalysisDispatcher.class);
        ossProperties = new OssProperties();
        ossProperties.setPartSize(PART_SIZE);
        ossProperties.setMaxMultipartFileSize(2L * 1024 * 1024 * 1024);
        ossProperties.setPartSignedUrlTtl(Duration.ofMinutes(15));
        ossProperties.setSessionTtl(Duration.ofHours(24));
        ossProperties.setCompletingTimeout(Duration.ofMinutes(2));

        PlatformTransactionManager txManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };

        service = new MultipartAudioUploadService(
                interviewService,
                interviewRecordMapper,
                analysisJobMapper,
                sessionMapper,
                audioStorageService,
                analysisDispatcher,
                ossProperties,
                txManager);
    }

    @Test
    void fullFlowInitSignPartsCompleteAndDispatchStageOne() {
        long fileSize = PART_SIZE + 1024L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(null);
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-100");
        when(sessionMapper.insert(any(AudioUploadSession.class))).thenReturn(1);

        MultipartInitResponse initResp = service.init(
                12L, new MultipartInitRequest("round1.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(initResp.uploadId()).isEqualTo("up-100");
        assertThat(initResp.partSize()).isEqualTo(PART_SIZE);
        assertThat(initResp.totalParts()).isEqualTo(2);
        assertThat(initResp.resumed()).isFalse();
        assertThat(initResp.uploadedParts()).isEmpty();

        AudioUploadSession session = uploadingSession(12L, "up-100", initResp.objectKey(), fileSize, 2);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-100")).thenReturn(session);
        OffsetDateTime expires = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(15);
        when(audioStorageService.generatePresignedPartUploadUrl(
                eq(session.getObjectKey()), eq("up-100"), anyInt(), eq(Duration.ofMinutes(15))))
                .thenAnswer(inv -> new PresignedUrlResult(
                        "https://oss.example/part-" + inv.getArgument(2), expires));

        SignPartsResponse signResp = service.signParts(12L, "up-100", new SignPartsRequest(List.of(1, 2, 1)));
        assertThat(signResp.urls()).hasSize(2);
        assertThat(signResp.urls().get(0).partNumber()).isEqualTo(1);
        assertThat(signResp.urls().get(1).partNumber()).isEqualTo(2);

        List<UploadedPartInfo> uploaded = List.of(
                new UploadedPartInfo(1, PART_SIZE, "etag-1"),
                new UploadedPartInfo(2, 1024L, "etag-2"));
        when(sessionMapper.compareAndSetStatus("up-100", UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING))
                .thenReturn(1);
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-100")).thenReturn(uploaded);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(sessionMapper.markCompleted(eq("up-100"), any(LocalDateTime.class))).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(108L);

        JobAccepted accepted = service.complete(12L, "up-100");
        assertThat(accepted.jobId()).isEqualTo(108L);
        assertThat(accepted.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
        verify(audioStorageService).completeMultipartUpload(session.getObjectKey(), "up-100", uploaded);
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);
    }

    @Test
    void initResumesExistingSessionAndReturnsUploadedPartsFromOss() {
        long fileSize = PART_SIZE * 2L + 500L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession existing = uploadingSession(12L, "up-existing", "interviews/12/original/a.mp3", fileSize, 3);
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(existing);
        List<UploadedPartInfo> ossParts = List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1"));
        when(audioStorageService.listUploadedParts(existing.getObjectKey(), "up-existing")).thenReturn(ossParts);

        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("a.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(resp.resumed()).isTrue();
        assertThat(resp.uploadId()).isEqualTo("up-existing");
        assertThat(resp.uploadedParts()).containsExactlyElementsOf(ossParts);
        verify(audioStorageService, never()).initiateMultipartUpload(anyString(), anyString());
    }

    @Test
    void initHandlesConcurrentDuplicateKeyByAbortingExtraUploadAndReturningWinner() {
        long fileSize = PART_SIZE * 2L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession winner = uploadingSession(12L, "up-winner", "interviews/12/original/w.mp3", fileSize, 2);
        when(sessionMapper.findActiveByInterviewId(12L)).thenReturn(null, winner);
        when(audioStorageService.initiateMultipartUpload(anyString(), eq("audio/mpeg"))).thenReturn("up-loser");
        when(sessionMapper.insert(any(AudioUploadSession.class)))
                .thenThrow(new DuplicateKeyException("uk_active_interview"));
        when(audioStorageService.listUploadedParts(winner.getObjectKey(), "up-winner")).thenReturn(List.of());

        MultipartInitResponse resp = service.init(
                12L, new MultipartInitRequest("w.mp3", fileSize, VALID_MD5, "audio/mpeg"));

        assertThat(resp.uploadId()).isEqualTo("up-winner");
        assertThat(resp.resumed()).isTrue();
        verify(audioStorageService).abortMultipartUpload(anyString(), eq("up-loser"));
    }

    @Test
    void completeIsIdempotentWhenAlreadyCompletedAndRejectsInFlightCompleting() {
        InterviewRecord transcoding = pendingInterview(12L);
        transcoding.setAnalysisStatus(AnalysisStatus.TRANSCODING);
        when(interviewService.requireActiveInterview(12L)).thenReturn(transcoding);

        AudioUploadSession completed = uploadingSession(12L, "up-done", "interviews/12/original/a.mp3", PART_SIZE, 1);
        completed.setStatus(UploadSessionStatus.COMPLETED);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-done")).thenReturn(completed);
        when(sessionMapper.compareAndSetStatus("up-done", UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING))
                .thenReturn(0);
        AnalysisJob job = new AnalysisJob();
        job.setId(205L);
        when(analysisJobMapper.selectOne(any())).thenReturn(job);

        JobAccepted idempotent = service.complete(12L, "up-done");
        assertThat(idempotent.jobId()).isEqualTo(205L);
        assertThat(idempotent.analysisStatus()).isEqualTo(AnalysisStatus.TRANSCODING);
        verify(audioStorageService, never()).completeMultipartUpload(anyString(), anyString(), any());

        AudioUploadSession inFlight = uploadingSession(12L, "up-busy", "interviews/12/original/b.mp3", PART_SIZE, 1);
        inFlight.setStatus(UploadSessionStatus.COMPLETING);
        inFlight.setUpdatedAt(LocalDateTime.now().minusSeconds(10));
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-busy")).thenReturn(inFlight);
        when(sessionMapper.compareAndSetStatus("up-busy", UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING))
                .thenReturn(0);

        assertThatThrownBy(() -> service.complete(12L, "up-busy"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void recoversTimedOutCompletingSessionWhenObjectExistsAndWhenMissing() {
        AudioUploadSession stuckExists = uploadingSession(12L, "up-stuck-1", "interviews/12/original/s1.mp3", PART_SIZE, 1);
        stuckExists.setStatus(UploadSessionStatus.COMPLETING);
        stuckExists.setUpdatedAt(LocalDateTime.now().minusMinutes(5));

        InterviewRecord pending = pendingInterview(12L);
        when(audioStorageService.doesObjectExist(stuckExists.getObjectKey())).thenReturn(true);
        when(interviewRecordMapper.selectById(12L)).thenReturn(pending);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(12L)).thenReturn(301L);

        boolean compensated = service.recoverStuckCompletingSession(stuckExists);
        assertThat(compensated).isTrue();
        verify(sessionMapper).markCompleted(eq("up-stuck-1"), any(LocalDateTime.class));
        verify(analysisDispatcher).dispatchTranscribeAndProofread(12L);

        AudioUploadSession stuckMissing = uploadingSession(13L, "up-stuck-2", "interviews/13/original/s2.mp3", PART_SIZE, 1);
        stuckMissing.setStatus(UploadSessionStatus.COMPLETING);
        stuckMissing.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        when(audioStorageService.doesObjectExist(stuckMissing.getObjectKey())).thenReturn(false);

        boolean rolledBack = service.recoverStuckCompletingSession(stuckMissing);
        assertThat(rolledBack).isFalse();
        verify(sessionMapper).compareAndSetStatus(
                "up-stuck-2", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
    }

    @Test
    void completeRejectsMissingOrWrongSizedPartsAndRollsBackToUploadingWithoutAbortingOss() {
        long fileSize = PART_SIZE + 2048L;
        when(interviewService.requireActiveInterview(12L)).thenReturn(pendingInterview(12L));
        AudioUploadSession session = uploadingSession(12L, "up-miss", "interviews/12/original/m.mp3", fileSize, 2);
        when(sessionMapper.findByInterviewIdAndUploadId(12L, "up-miss")).thenReturn(session);
        when(sessionMapper.compareAndSetStatus("up-miss", UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING))
                .thenReturn(1);
        when(audioStorageService.listUploadedParts(session.getObjectKey(), "up-miss"))
                .thenReturn(List.of(new UploadedPartInfo(1, PART_SIZE, "etag-1")));

        assertThatThrownBy(() -> service.complete(12L, "up-miss"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("缺失分片: [2]")
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        verify(sessionMapper).compareAndSetStatus("up-miss", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
        verify(audioStorageService, never()).abortMultipartUpload(anyString(), anyString());
        verify(audioStorageService, never()).completeMultipartUpload(anyString(), anyString(), any());
    }

    private InterviewRecord pendingInterview(Long id) {
        InterviewRecord record = new InterviewRecord();
        record.setId(id);
        record.setUserId(1L);
        record.setAnalysisStatus(AnalysisStatus.PENDING);
        record.setDeleted(false);
        return record;
    }

    private AudioUploadSession uploadingSession(
            Long interviewId, String uploadId, String objectKey, long fileSize, int totalParts) {
        AudioUploadSession session = new AudioUploadSession();
        session.setId(1L);
        session.setUserId(1L);
        session.setInterviewId(interviewId);
        session.setFileName("audio.mp3");
        session.setContentType("audio/mpeg");
        session.setFileMd5(VALID_MD5);
        session.setFileSize(fileSize);
        session.setPartSize(PART_SIZE);
        session.setTotalParts(totalParts);
        session.setObjectKey(objectKey);
        session.setUploadId(uploadId);
        session.setStatus(UploadSessionStatus.UPLOADING);
        session.setExpiresAt(LocalDateTime.now().plusHours(24));
        session.setCreatedAt(LocalDateTime.now().minusMinutes(1));
        session.setUpdatedAt(LocalDateTime.now().minusMinutes(1));
        return session;
    }
}
