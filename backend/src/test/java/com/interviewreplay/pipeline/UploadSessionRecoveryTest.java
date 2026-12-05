package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.UploadSessionStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.AudioUploadSession;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.AudioUploadSessionMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.service.InterviewService;
import com.interviewreplay.service.MultipartAudioUploadService;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class UploadSessionRecoveryTest {

    private PipelineStore store;
    private ThreadPoolAnalysisDispatcher dispatcher;
    private PlatformTransactionManager txManager;
    private AudioUploadSessionMapper sessionMapper;
    private InterviewRecordMapper interviewRecordMapper;
    private AudioStorageService audioStorageService;
    private AnalysisDispatcher analysisDispatcher;
    private MultipartAudioUploadService uploadService;
    private AnalysisRecoveryRunner recoveryRunner;

    @BeforeAll
    static void initMybatisLambdaCache() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
    }

    @BeforeEach
    void setUp() {
        store = mock(PipelineStore.class);
        dispatcher = mock(ThreadPoolAnalysisDispatcher.class);
        txManager = new PlatformTransactionManager() {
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
        sessionMapper = mock(AudioUploadSessionMapper.class);
        interviewRecordMapper = mock(InterviewRecordMapper.class);
        audioStorageService = mock(AudioStorageService.class);
        analysisDispatcher = mock(AnalysisDispatcher.class);

        OssProperties ossProperties = new OssProperties();
        ossProperties.setCompletingTimeout(Duration.ofMinutes(2));

        uploadService = new MultipartAudioUploadService(
                mock(InterviewService.class),
                interviewRecordMapper,
                mock(AnalysisJobMapper.class),
                sessionMapper,
                audioStorageService,
                analysisDispatcher,
                ossProperties,
                txManager);

        @SuppressWarnings("unchecked")
        ObjectProvider<MultipartAudioUploadService> uploadProvider = mock(ObjectProvider.class);
        when(uploadProvider.getIfAvailable()).thenReturn(uploadService);

        recoveryRunner = new AnalysisRecoveryRunner(store, dispatcher, txManager, null, uploadProvider);
    }

    @Test
    void startupRecoveryCompensatesExistingObjectAndRollsBackMissingObject() {
        when(store.findIncompleteJobs()).thenReturn(List.of());

        AudioUploadSession existsSession = stuckSession(10L, "up-exists", "interviews/10/original/a.mp3");
        AudioUploadSession missingSession = stuckSession(11L, "up-missing", "interviews/11/original/b.mp3");
        when(sessionMapper.findStuckCompletingSessions(any(LocalDateTime.class)))
                .thenReturn(List.of(existsSession, missingSession));

        when(audioStorageService.doesObjectExist("interviews/10/original/a.mp3")).thenReturn(true);
        InterviewRecord pendingRecord = new InterviewRecord();
        pendingRecord.setId(10L);
        pendingRecord.setDeleted(false);
        pendingRecord.setAnalysisStatus(AnalysisStatus.PENDING);
        when(interviewRecordMapper.selectById(10L)).thenReturn(pendingRecord);
        when(interviewRecordMapper.update(isNull(), any())).thenReturn(1);
        when(analysisDispatcher.dispatchTranscribeAndProofread(10L)).thenReturn(501L);

        when(audioStorageService.doesObjectExist("interviews/11/original/b.mp3")).thenReturn(false);

        recoveryRunner.run(new DefaultApplicationArguments());

        verify(sessionMapper).markCompleted(eq("up-exists"), any(LocalDateTime.class));
        verify(analysisDispatcher).dispatchTranscribeAndProofread(10L);
        verify(sessionMapper).compareAndSetStatus(
                "up-missing", UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(11L);
    }

    @Test
    void startupRecoveryDoesNotDuplicateDispatchWhenAlreadyTranscoding() {
        AudioUploadSession existsSession = stuckSession(12L, "up-already", "interviews/12/original/c.mp3");
        when(sessionMapper.findStuckCompletingSessions(any(LocalDateTime.class)))
                .thenReturn(List.of(existsSession));
        when(audioStorageService.doesObjectExist("interviews/12/original/c.mp3")).thenReturn(true);

        InterviewRecord transcodingRecord = new InterviewRecord();
        transcodingRecord.setId(12L);
        transcodingRecord.setDeleted(false);
        transcodingRecord.setOriginalAudioKey("interviews/12/original/c.mp3");
        transcodingRecord.setAnalysisStatus(AnalysisStatus.TRANSCODING);
        when(interviewRecordMapper.selectById(12L)).thenReturn(transcodingRecord);

        int count = uploadService.recoverStuckCompletingSessions();

        assertThat(count).isEqualTo(1);
        verify(sessionMapper).markCompleted(eq("up-already"), any(LocalDateTime.class));
        verify(interviewRecordMapper, never()).update(isNull(), any());
        verify(analysisDispatcher, never()).dispatchTranscribeAndProofread(12L);
    }

    private AudioUploadSession stuckSession(Long interviewId, String uploadId, String objectKey) {
        AudioUploadSession session = new AudioUploadSession();
        session.setId(interviewId);
        session.setInterviewId(interviewId);
        session.setUploadId(uploadId);
        session.setObjectKey(objectKey);
        session.setFileSize(5242880L);
        session.setFileMd5("d41d8cd98f00b204e9800998ecf8427e");
        session.setStatus(UploadSessionStatus.COMPLETING);
        session.setUpdatedAt(LocalDateTime.now().minusMinutes(5));
        return session;
    }
}
