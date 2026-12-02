package com.interviewreplay.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class AudioService {
    public static final long MAX_AUDIO_FILE_SIZE = 200L * 1024 * 1024;
    public static final Duration DEFAULT_SIGNED_URL_TTL = Duration.ofMinutes(30);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("mp3", "m4a", "wav", "aac", "flac", "ogg");

    private final InterviewService interviewService;
    private final InterviewRecordMapper interviewRecordMapper;
    private final AudioStorageService audioStorageService;
    private final AnalysisDispatcher analysisDispatcher;
    private final OssProperties ossProperties;

    public AudioService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            AudioStorageService audioStorageService,
            AnalysisDispatcher analysisDispatcher,
            OssProperties ossProperties) {
        this.interviewService = interviewService;
        this.interviewRecordMapper = interviewRecordMapper;
        this.audioStorageService = audioStorageService;
        this.analysisDispatcher = analysisDispatcher;
        this.ossProperties = ossProperties;
    }

    public JobAccepted uploadAudio(Long interviewId, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_AUDIO_FILE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String extension = extractAndValidateExtension(file.getOriginalFilename());

        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        if (record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_STATE);
        }

        String objectKey = buildOriginalObjectKey(interviewId, extension);
        String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";

        try (InputStream inputStream = file.getInputStream()) {
            audioStorageService.upload(objectKey, inputStream, file.getSize(), contentType);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }

        int updated = interviewRecordMapper.update(
                null,
                Wrappers.<InterviewRecord>lambdaUpdate()
                        .eq(InterviewRecord::getId, interviewId)
                        .eq(InterviewRecord::getDeleted, false)
                        .eq(InterviewRecord::getAnalysisStatus, AnalysisStatus.PENDING)
                        .set(InterviewRecord::getOriginalAudioKey, objectKey)
                        .set(InterviewRecord::getNormalizedAudioKey, null)
                        .set(InterviewRecord::getAudioDurationMs, null)
                        .set(InterviewRecord::getAudioFileSize, file.getSize())
                        .set(InterviewRecord::getLastErrorMessage, null));
        if (updated == 0) {
            audioStorageService.deleteIfExists(objectKey);
            throw new BusinessException(ErrorCode.INVALID_STATE);
        }

        Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
        return new JobAccepted(jobId, AnalysisStatus.TRANSCODING);
    }

    public PresignedUrlResult getAudioUrl(Long interviewId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        String audioKey = hasText(record.getNormalizedAudioKey())
                ? record.getNormalizedAudioKey()
                : record.getOriginalAudioKey();
        if (!hasText(audioKey)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        Duration ttl = ossProperties != null && ossProperties.getSignedUrlTtl() != null
                ? ossProperties.getSignedUrlTtl()
                : DEFAULT_SIGNED_URL_TTL;
        return audioStorageService.generatePresignedUrl(audioKey, ttl);
    }

    private String extractAndValidateExtension(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        int dotIndex = originalFilename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == originalFilename.length() - 1) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String ext = originalFilename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        return ext;
    }

    private String buildOriginalObjectKey(Long interviewId, String extension) {
        return "interviews/" + interviewId + "/original/" + UUID.randomUUID() + "." + extension;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
