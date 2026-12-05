package com.interviewreplay.service;

import com.aliyun.oss.OSSException;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
import com.interviewreplay.entity.dto.SignedPartUrl;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MultipartAudioUploadService {
    private static final Logger log = LoggerFactory.getLogger(MultipartAudioUploadService.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("mp3", "m4a", "wav", "aac", "flac", "ogg");
    private static final Pattern MD5_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
    private static final int MAX_SIGN_PARTS_BATCH = 100;
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private final InterviewService interviewService;
    private final InterviewRecordMapper interviewRecordMapper;
    private final AnalysisJobMapper analysisJobMapper;
    private final AudioUploadSessionMapper sessionMapper;
    private final AudioStorageService audioStorageService;
    private final AnalysisDispatcher analysisDispatcher;
    private final OssProperties ossProperties;
    private final TransactionTemplate transactionTemplate;

    public MultipartAudioUploadService(
            InterviewService interviewService,
            InterviewRecordMapper interviewRecordMapper,
            AnalysisJobMapper analysisJobMapper,
            AudioUploadSessionMapper sessionMapper,
            AudioStorageService audioStorageService,
            AnalysisDispatcher analysisDispatcher,
            OssProperties ossProperties,
            PlatformTransactionManager transactionManager) {
        this.interviewService = interviewService;
        this.interviewRecordMapper = interviewRecordMapper;
        this.analysisJobMapper = analysisJobMapper;
        this.sessionMapper = sessionMapper;
        this.audioStorageService = audioStorageService;
        this.analysisDispatcher = analysisDispatcher;
        this.ossProperties = ossProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public MultipartInitResponse init(Long interviewId, MultipartInitRequest request) {
        if (request == null || request.fileSize() == null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT);
        }
        String extension = extractAndValidateExtension(request.fileName());
        long maxSize = ossProperties.getMaxMultipartFileSize();
        long fileSize = request.fileSize();
        if (fileSize < 1 || fileSize > maxSize) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件大小超出允许范围");
        }
        String normalizedMd5 = normalizeAndValidateMd5(request.fileMd5());
        String contentType = hasText(request.contentType()) ? request.contentType().trim() : DEFAULT_CONTENT_TYPE;

        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        if (record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "当前档案状态不允许上传音频");
        }

        int partSize = ossProperties.getPartSize();
        int totalParts = calculateTotalParts(fileSize, partSize);
        LocalDateTime now = LocalDateTime.now();

        AudioUploadSession active = sessionMapper.findActiveByInterviewId(interviewId);
        if (active != null) {
            if (active.getStatus() == UploadSessionStatus.COMPLETING) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "文件正在合并中，请稍候");
            }
            if (isExpired(active, now)) {
                expireSessionAndAbort(active);
            } else if (!isSameFileSession(active, normalizedMd5, fileSize, partSize)) {
                abortSession(active);
            } else {
                try {
                    List<UploadedPartInfo> uploadedParts = audioStorageService.listUploadedParts(
                            active.getObjectKey(), active.getUploadId());
                    return toInitResponse(active, true, uploadedParts);
                } catch (OSSException ex) {
                    if ("NoSuchUpload".equals(ex.getErrorCode())) {
                        sessionMapper.compareAndSetStatus(
                                active.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED);
                    } else {
                        throw ex;
                    }
                }
            }
        }

        String objectKey = buildOriginalObjectKey(interviewId, extension);
        String uploadId = audioStorageService.initiateMultipartUpload(objectKey, contentType);
        Duration sessionTtl = ossProperties.getSessionTtl() != null
                ? ossProperties.getSessionTtl()
                : Duration.ofHours(24);

        AudioUploadSession session = new AudioUploadSession();
        session.setUserId(record.getUserId() != null ? record.getUserId() : 1L);
        session.setInterviewId(interviewId);
        session.setFileName(request.fileName().trim());
        session.setContentType(contentType);
        session.setFileMd5(normalizedMd5);
        session.setFileSize(fileSize);
        session.setPartSize(partSize);
        session.setTotalParts(totalParts);
        session.setObjectKey(objectKey);
        session.setUploadId(uploadId);
        session.setStatus(UploadSessionStatus.UPLOADING);
        session.setExpiresAt(now.plus(sessionTtl));

        try {
            sessionMapper.insert(session);
            return toInitResponse(session, false, List.of());
        } catch (DuplicateKeyException ex) {
            safeAbortMultipartUpload(objectKey, uploadId);
            AudioUploadSession winner = sessionMapper.findActiveByInterviewId(interviewId);
            if (winner != null
                    && winner.getStatus() == UploadSessionStatus.UPLOADING
                    && isSameFileSession(winner, normalizedMd5, fileSize, partSize)) {
                List<UploadedPartInfo> uploadedParts = audioStorageService.listUploadedParts(
                        winner.getObjectKey(), winner.getUploadId());
                return toInitResponse(winner, true, uploadedParts);
            }
            throw new BusinessException(ErrorCode.INVALID_STATE, "存在并发上传会话，请重试");
        } catch (RuntimeException ex) {
            safeAbortMultipartUpload(objectKey, uploadId);
            throw ex;
        }
    }

    public SignPartsResponse signParts(Long interviewId, String uploadId, SignPartsRequest request) {
        interviewService.requireActiveInterview(interviewId);
        if (request == null || request.partNumbers() == null || request.partNumbers().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "分片编号列表不能为空");
        }

        AudioUploadSession session = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
        if (session == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传会话不存在");
        }
        if (session.getStatus() != UploadSessionStatus.UPLOADING) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态不允许签发分片链接");
        }
        if (isExpired(session, LocalDateTime.now())) {
            expireSessionAndAbort(session);
            throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已过期，请重新初始化");
        }

        LinkedHashSet<Integer> distinctParts = new LinkedHashSet<>();
        for (Integer partNumber : request.partNumbers()) {
            if (partNumber == null || partNumber < 1 || partNumber > session.getTotalParts()) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "分片编号超出范围");
            }
            distinctParts.add(partNumber);
        }
        if (distinctParts.size() > MAX_SIGN_PARTS_BATCH) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "单次签发分片数量不能超过 100");
        }

        Duration ttl = ossProperties.getPartSignedUrlTtl();
        List<SignedPartUrl> urls = new ArrayList<>(distinctParts.size());
        OffsetDateTime expiresAt = null;
        for (Integer partNumber : distinctParts) {
            PresignedUrlResult signed = audioStorageService.generatePresignedPartUploadUrl(
                    session.getObjectKey(), session.getUploadId(), partNumber, ttl);
            if (expiresAt == null) {
                expiresAt = signed.expiresAt();
            }
            urls.add(new SignedPartUrl(partNumber, signed.url()));
        }
        return new SignPartsResponse(expiresAt, urls);
    }

    public JobAccepted complete(Long interviewId, String uploadId) {
        InterviewRecord record = interviewService.requireActiveInterview(interviewId);
        AudioUploadSession session = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
        if (session == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "上传会话不存在");
        }

        int claimed = sessionMapper.compareAndSetStatus(
                uploadId, UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING);
        if (claimed == 0) {
            AudioUploadSession current = sessionMapper.findByInterviewIdAndUploadId(interviewId, uploadId);
            if (current == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "上传会话不存在");
            }
            if (current.getStatus() == UploadSessionStatus.COMPLETED) {
                return buildIdempotentAccepted(interviewId);
            }
            if (current.getStatus() == UploadSessionStatus.COMPLETING) {
                if (!isCompletingTimedOut(current, LocalDateTime.now())) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "文件正在合并中，请稍候");
                }
                boolean recoveredCompleted = recoverStuckCompletingSession(current);
                if (recoveredCompleted) {
                    return buildIdempotentAccepted(interviewId);
                }
                int reclaimed = sessionMapper.compareAndSetStatus(
                        uploadId, UploadSessionStatus.UPLOADING, UploadSessionStatus.COMPLETING);
                if (reclaimed == 0) {
                    throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话状态已变更，请重试");
                }
                session = current;
            } else {
                throw new BusinessException(ErrorCode.INVALID_STATE, "上传会话已结束或已取消");
            }
        }

        if (record.getAnalysisStatus() != null && record.getAnalysisStatus() != AnalysisStatus.PENDING) {
            sessionMapper.compareAndSetStatus(
                    uploadId, UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
            throw new BusinessException(ErrorCode.INVALID_STATE, "当前档案状态不允许合并音频");
        }

        try {
            List<UploadedPartInfo> uploadedParts = audioStorageService.listUploadedParts(
                    session.getObjectKey(), uploadId);
            List<UploadedPartInfo> validatedParts = validateParts(session, uploadedParts);
            audioStorageService.completeMultipartUpload(session.getObjectKey(), uploadId, validatedParts);
        } catch (RuntimeException ex) {
            sessionMapper.compareAndSetStatus(
                    uploadId, UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
            throw ex;
        }

        AudioUploadSession completedSession = session;
        boolean bound = Boolean.TRUE.equals(transactionTemplate.execute(txStatus -> {
            int updated = interviewRecordMapper.update(
                    null,
                    Wrappers.<InterviewRecord>lambdaUpdate()
                            .eq(InterviewRecord::getId, interviewId)
                            .eq(InterviewRecord::getDeleted, false)
                            .eq(InterviewRecord::getAnalysisStatus, AnalysisStatus.PENDING)
                            .set(InterviewRecord::getOriginalAudioKey, completedSession.getObjectKey())
                            .set(InterviewRecord::getNormalizedAudioKey, null)
                            .set(InterviewRecord::getAudioDurationMs, null)
                            .set(InterviewRecord::getAudioFileSize, completedSession.getFileSize())
                            .set(InterviewRecord::getAudioMd5, completedSession.getFileMd5())
                            .set(InterviewRecord::getLastErrorMessage, null));
            if (updated == 0) {
                return false;
            }
            sessionMapper.markCompleted(uploadId, LocalDateTime.now());
            return true;
        }));

        if (!bound) {
            audioStorageService.deleteIfExists(completedSession.getObjectKey());
            sessionMapper.compareAndSetStatus(
                    uploadId, UploadSessionStatus.COMPLETING, UploadSessionStatus.ABORTED);
            throw new BusinessException(ErrorCode.INVALID_STATE, "档案已删除或状态已变更");
        }

        Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
        return new JobAccepted(jobId, AnalysisStatus.TRANSCODING);
    }

    /**
     * Scan and recover all upload sessions stuck in COMPLETING beyond completingTimeout.
     */
    public int recoverStuckCompletingSessions() {
        Duration timeout = ossProperties.getCompletingTimeout() != null
                ? ossProperties.getCompletingTimeout()
                : Duration.ofMinutes(2);
        LocalDateTime cutoff = LocalDateTime.now().minus(timeout);
        List<AudioUploadSession> stuckSessions = sessionMapper.findStuckCompletingSessions(cutoff);
        if (stuckSessions == null || stuckSessions.isEmpty()) {
            return 0;
        }
        int recovered = 0;
        for (AudioUploadSession session : stuckSessions) {
            try {
                recoverStuckCompletingSession(session);
                recovered++;
            } catch (Exception ex) {
                log.warn("Failed to recover stuck COMPLETING upload session {}: {}",
                        session.getUploadId(), ex.getMessage());
            }
        }
        return recovered;
    }

    /**
     * Recover a session stuck in COMPLETING state beyond completingTimeout.
     *
     * @return true if the merged OSS object exists and session was compensated to COMPLETED;
     *         false if object does not exist and session was rolled back to UPLOADING.
     */
    public boolean recoverStuckCompletingSession(AudioUploadSession session) {
        boolean exists = audioStorageService.doesObjectExist(session.getObjectKey());
        if (!exists) {
            sessionMapper.compareAndSetStatus(
                    session.getUploadId(), UploadSessionStatus.COMPLETING, UploadSessionStatus.UPLOADING);
            log.info("Rolled back stuck COMPLETING upload session {} (interviewId={}) to UPLOADING",
                    session.getUploadId(), session.getInterviewId());
            return false;
        }

        transactionTemplate.executeWithoutResult(txStatus -> {
            sessionMapper.markCompleted(session.getUploadId(), LocalDateTime.now());
            InterviewRecord record = interviewRecordMapper.selectById(session.getInterviewId());
            if (record != null
                    && !Boolean.TRUE.equals(record.getDeleted())
                    && !hasText(record.getOriginalAudioKey())) {
                interviewRecordMapper.update(
                        null,
                        Wrappers.<InterviewRecord>lambdaUpdate()
                                .eq(InterviewRecord::getId, session.getInterviewId())
                                .eq(InterviewRecord::getDeleted, false)
                                .isNull(InterviewRecord::getOriginalAudioKey)
                                .set(InterviewRecord::getOriginalAudioKey, session.getObjectKey())
                                .set(InterviewRecord::getNormalizedAudioKey, null)
                                .set(InterviewRecord::getAudioDurationMs, null)
                                .set(InterviewRecord::getAudioFileSize, session.getFileSize())
                                .set(InterviewRecord::getAudioMd5, session.getFileMd5())
                                .set(InterviewRecord::getLastErrorMessage, null));
            }
        });

        InterviewRecord latest = interviewRecordMapper.selectById(session.getInterviewId());
        if (latest != null
                && !Boolean.TRUE.equals(latest.getDeleted())
                && latest.getAnalysisStatus() == AnalysisStatus.PENDING) {
            try {
                analysisDispatcher.dispatchTranscribeAndProofread(session.getInterviewId());
            } catch (BusinessException ex) {
                if (ex.getErrorCode() != ErrorCode.INVALID_STATE) {
                    throw ex;
                }
                log.info("StageOne already dispatched for interviewId={} during upload recovery",
                        session.getInterviewId());
            }
        }
        log.info("Compensated stuck COMPLETING upload session {} (interviewId={}) to COMPLETED",
                session.getUploadId(), session.getInterviewId());
        return true;
    }

    private JobAccepted buildIdempotentAccepted(Long interviewId) {
        InterviewRecord latest = interviewService.requireActiveInterview(interviewId);
        if (latest.getAnalysisStatus() == AnalysisStatus.PENDING) {
            try {
                Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(interviewId);
                return new JobAccepted(jobId, AnalysisStatus.TRANSCODING);
            } catch (BusinessException ex) {
                if (ex.getErrorCode() != ErrorCode.INVALID_STATE) {
                    throw ex;
                }
                latest = interviewService.requireActiveInterview(interviewId);
            }
        }
        AnalysisJob latestJob = analysisJobMapper.selectOne(
                Wrappers.<AnalysisJob>lambdaQuery()
                        .eq(AnalysisJob::getInterviewId, interviewId)
                        .orderByDesc(AnalysisJob::getId)
                        .last("LIMIT 1"));
        Long jobId = latestJob != null ? latestJob.getId() : null;
        AnalysisStatus status = latest.getAnalysisStatus() != null
                ? latest.getAnalysisStatus()
                : AnalysisStatus.TRANSCODING;
        return new JobAccepted(jobId, status);
    }

    private List<UploadedPartInfo> validateParts(
            AudioUploadSession session, List<UploadedPartInfo> uploadedParts) {
        Map<Integer, UploadedPartInfo> byPartNumber = uploadedParts.stream()
                .collect(Collectors.toMap(
                        UploadedPartInfo::partNumber,
                        Function.identity(),
                        (a, b) -> b));

        int totalParts = session.getTotalParts();
        int partSize = session.getPartSize();
        long fileSize = session.getFileSize();

        List<Integer> missingParts = new ArrayList<>();
        List<Integer> invalidSizeParts = new ArrayList<>();
        List<UploadedPartInfo> validated = new ArrayList<>(totalParts);

        for (int partNumber = 1; partNumber <= totalParts; partNumber++) {
            UploadedPartInfo part = byPartNumber.get(partNumber);
            if (part == null) {
                missingParts.add(partNumber);
                continue;
            }
            long expectedSize = expectedPartSize(partNumber, totalParts, partSize, fileSize);
            if (part.size() != expectedSize) {
                invalidSizeParts.add(partNumber);
                continue;
            }
            validated.add(part);
        }

        if (!missingParts.isEmpty() || !invalidSizeParts.isEmpty()) {
            StringBuilder detail = new StringBuilder("分片校验失败");
            if (!missingParts.isEmpty()) {
                detail.append("，缺失分片: ").append(missingParts);
            }
            if (!invalidSizeParts.isEmpty()) {
                detail.append("，大小不符分片: ").append(invalidSizeParts);
            }
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, detail.toString());
        }
        return validated;
    }

    private long expectedPartSize(int partNumber, int totalParts, int partSize, long fileSize) {
        if (partNumber < totalParts) {
            return partSize;
        }
        return fileSize - (long) (totalParts - 1) * partSize;
    }

    private void expireSessionAndAbort(AudioUploadSession session) {
        sessionMapper.compareAndSetStatus(
                session.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.EXPIRED);
        safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
    }

    private void abortSession(AudioUploadSession session) {
        sessionMapper.compareAndSetStatus(
                session.getUploadId(), UploadSessionStatus.UPLOADING, UploadSessionStatus.ABORTED);
        safeAbortMultipartUpload(session.getObjectKey(), session.getUploadId());
    }

    private void safeAbortMultipartUpload(String objectKey, String uploadId) {
        try {
            audioStorageService.abortMultipartUpload(objectKey, uploadId);
        } catch (RuntimeException ex) {
            log.warn("Best-effort abortMultipartUpload failed for uploadId={}, objectKey={}: {}",
                    uploadId, objectKey, ex.getMessage());
        }
    }

    private boolean isExpired(AudioUploadSession session, LocalDateTime now) {
        return session.getExpiresAt() != null && !session.getExpiresAt().isAfter(now);
    }

    private boolean isCompletingTimedOut(AudioUploadSession session, LocalDateTime now) {
        Duration timeout = ossProperties.getCompletingTimeout() != null
                ? ossProperties.getCompletingTimeout()
                : Duration.ofMinutes(2);
        LocalDateTime reference = session.getUpdatedAt() != null ? session.getUpdatedAt() : session.getCreatedAt();
        return reference != null && !reference.plus(timeout).isAfter(now);
    }

    private boolean isSameFileSession(
            AudioUploadSession session, String normalizedMd5, long fileSize, int partSize) {
        return normalizedMd5.equals(session.getFileMd5())
                && Long.valueOf(fileSize).equals(session.getFileSize())
                && Integer.valueOf(partSize).equals(session.getPartSize());
    }

    private int calculateTotalParts(long fileSize, int partSize) {
        return (int) ((fileSize + partSize - 1L) / partSize);
    }

    private MultipartInitResponse toInitResponse(
            AudioUploadSession session, boolean resumed, List<UploadedPartInfo> uploadedParts) {
        OffsetDateTime expiresAt = session.getExpiresAt() == null
                ? null
                : session.getExpiresAt()
                        .atZone(ZoneId.systemDefault())
                        .toOffsetDateTime()
                        .withOffsetSameInstant(ZoneOffset.UTC);
        return new MultipartInitResponse(
                session.getUploadId(),
                session.getObjectKey(),
                session.getPartSize(),
                session.getTotalParts(),
                resumed,
                expiresAt,
                uploadedParts);
    }

    private String extractAndValidateExtension(String fileName) {
        if (!hasText(fileName)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件名不能为空");
        }
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件缺少扩展名");
        }
        String ext = fileName.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "不支持的音频格式: " + ext);
        }
        return ext;
    }

    private String normalizeAndValidateMd5(String fileMd5) {
        if (!hasText(fileMd5)) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件 MD5 不能为空");
        }
        String normalized = fileMd5.trim().toLowerCase(Locale.ROOT);
        if (!MD5_PATTERN.matcher(normalized).matches()) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "文件 MD5 格式非法");
        }
        return normalized;
    }

    private String buildOriginalObjectKey(Long interviewId, String extension) {
        return "interviews/" + interviewId + "/original/" + UUID.randomUUID() + "." + extension;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
