package com.interviewreplay.service;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.GenerateSummaryRequest;
import com.interviewreplay.entity.dto.GenerateSummaryResponse;
import com.interviewreplay.entity.dto.SmartSummaryView;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.entity.dto.UpdateSummaryRequest;
import com.interviewreplay.integration.llm.DeepSeekLlmClient;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import com.interviewreplay.pipeline.PipelineStore;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SummaryService {

    private static final int MAX_OVERVIEW_LENGTH = 1000;
    private static final int MAX_CHAPTER_TITLE_LENGTH = 128;
    private static final int MAX_CHAPTER_SUMMARY_LENGTH = 500;
    private static final Set<AnalysisStatus> SUMMARY_ALLOWED_INTERVIEW_STATUSES = EnumSet.of(
            AnalysisStatus.READY_FOR_EXTRACT,
            AnalysisStatus.EXTRACTING,
            AnalysisStatus.EXTRACT_FAILED,
            AnalysisStatus.COMPLETED);

    private final PipelineStore store;
    private final AnalysisDispatcher analysisDispatcher;
    private final TransactionTemplate transactionTemplate;

    public SummaryService(
            PipelineStore store,
            AnalysisDispatcher analysisDispatcher,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.analysisDispatcher = analysisDispatcher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // READ_COMMITTED ensures findJobById(activeJobId) after FOR UPDATE always reads the
        // latest committed analysis_job row instead of a stale REPEATABLE READ MVCC snapshot.
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public SmartSummaryView getSummary(Long interviewId) {
        InterviewRecord record = requireActiveInterview(interviewId);
        InterviewSummary summary = store.findSummaryByInterviewId(interviewId);
        return toView(record, summary);
    }

    public GenerateSummaryResponse generateSummary(Long interviewId, GenerateSummaryRequest request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("SummaryService.generateSummary must be invoked outside an active transaction");
        }
        GenerateSummaryRequest effectiveReq = request != null
                ? request
                : new GenerateSummaryRequest(false, false, null);

        // Pre-ensure row exists in autocommit before starting the FOR UPDATE transaction
        // so concurrent callers never hit InnoDB INSERT IGNORE S-lock -> X-lock upgrade deadlocks.
        store.ensureSummaryRowExists(interviewId);

        DispatchPlan plan = transactionTemplate.execute(txStatus -> {
            InterviewRecord record = requireActiveInterview(interviewId);
            int transcriptVersion = record.getTranscriptVersion() != null ? record.getTranscriptVersion() : 0;
            if (transcriptVersion < 1
                    || record.getAnalysisStatus() == null
                    || !SUMMARY_ALLOWED_INTERVIEW_STATUSES.contains(record.getAnalysisStatus())) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "逐字稿尚未就绪，暂不能生成智能摘要");
            }
            List<TranscriptSegment> segments = store.listTranscriptSegments(interviewId);
            boolean hasActiveSegment = segments != null && segments.stream().anyMatch(TranscriptService::isActive);
            if (!hasActiveSegment) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "无有效逐字稿句子，暂不能生成智能摘要");
            }

            InterviewSummary summary = store.lockOrInitSummary(interviewId);
            if (summary == null) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "初始化智能摘要状态失败");
            }

            // 1. Concurrency guard: if an active summary job is still QUEUED/RUNNING, return it idempotently.
            if (summary.getStatus() == SummaryStatus.GENERATING && summary.getActiveJobId() != null) {
                AnalysisJob activeJob = store.findJobById(summary.getActiveJobId());
                if (activeJob != null
                        && (activeJob.getStatus() == JobStatus.QUEUED || activeJob.getStatus() == JobStatus.RUNNING)) {
                    return DispatchPlan.alreadyRunning(activeJob.getId());
                }
            }

            // 2. Same-session result reuse when not forceRegenerate.
            if (!effectiveReq.isForceRegenerate()
                    && summary.getContentJson() != null
                    && Objects.equals(summary.getSourceTranscriptVersion(), transcriptVersion)
                    && Objects.equals(summary.getPromptVersion(), DeepSeekLlmClient.SUMMARY_PROMPT_VERSION)) {
                return DispatchPlan.reused(toView(record, summary));
            }

            // 3. Manual modification overwrite guard + expectedSummaryVersion check.
            if (Boolean.TRUE.equals(summary.getManuallyModified())) {
                if (!effectiveReq.isConfirmedOverwrite()) {
                    throw new BusinessException(
                            ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED,
                            "请确认覆盖已人工修改的智能摘要");
                }
                Integer expectedVersion = effectiveReq.expectedSummaryVersion();
                int currentSummaryVersion = summary.getSummaryVersion() != null ? summary.getSummaryVersion() : 0;
                if (expectedVersion == null || expectedVersion != currentSummaryVersion) {
                    throw new BusinessException(
                            ErrorCode.INVALID_STATE,
                            "摘要内容已更新，请刷新查看最新版本后再确认覆盖");
                }
            }

            // 4. Create independent GENERATE_SUMMARY job and bind active_job_id (preserving existing content_json).
            AnalysisJob job = new AnalysisJob();
            job.setInterviewId(interviewId);
            job.setJobType(JobType.GENERATE_SUMMARY);
            job.setStatus(JobStatus.QUEUED);
            job.setCurrentStage(JobStage.SUMMARIZING);
            job.setInputTranscriptVersion(transcriptVersion);
            job.setMqSendStatus(MqSendStatus.PENDING);
            job.setMqSendRetryCount(0);
            job.setCreatedAt(LocalDateTime.now());
            store.insertJob(job);

            boolean started = store.beginSummaryGeneration(interviewId, job.getId());
            if (!started) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "启动智能摘要生成失败，请重试");
            }
            return DispatchPlan.dispatched(job.getId());
        });

        if (plan == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "生成智能摘要失败");
        }
        if (plan.response() != null) {
            return plan.response();
        }

        // Transaction has committed and released its DB connection; dispatch asynchronously.
        analysisDispatcher.dispatchSummaryJob(plan.jobIdToDispatch(), interviewId);
        return new GenerateSummaryResponse(plan.jobIdToDispatch(), SummaryStatus.GENERATING, false, false, null);
    }

    public SmartSummaryView updateSummary(Long interviewId, UpdateSummaryRequest request) {
        if (request == null || request.expectedSummaryVersion() == null) {
            throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "缺少摘要版本号 expectedSummaryVersion");
        }
        return transactionTemplate.execute(txStatus -> {
            InterviewRecord record = requireActiveInterview(interviewId);
            InterviewSummary summary = store.lockOrInitSummary(interviewId);
            if (summary == null || summary.getContentJson() == null) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "尚未生成智能摘要，无法编辑");
            }
            if (summary.getStatus() == SummaryStatus.GENERATING) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "智能摘要生成中，暂不支持编辑");
            }
            int currentVersion = summary.getSummaryVersion() != null ? summary.getSummaryVersion() : 0;
            if (request.expectedSummaryVersion() != currentVersion) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "摘要版本已过期，请刷新后重试");
            }

            SummaryContent existing = summary.getContentJson();
            SummaryContent updated = applyManualUpdates(existing, request);
            if (Objects.equals(existing, updated)) {
                return toView(record, summary);
            }

            boolean ok = store.updateSummaryManualEdit(interviewId, currentVersion, updated);
            if (!ok) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "摘要版本冲突，请刷新后重试");
            }
            InterviewSummary refreshed = store.findSummaryByInterviewId(interviewId);
            return toView(record, refreshed);
        });
    }

    private SummaryContent applyManualUpdates(SummaryContent existing, UpdateSummaryRequest request) {
        String overview = existing.overview();
        if (request.overview() != null) {
            String trimmed = request.overview().trim();
            if (trimmed.isEmpty()) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "面试总结不能为空");
            }
            if (trimmed.length() > MAX_OVERVIEW_LENGTH) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "面试总结长度不能超过 " + MAX_OVERVIEW_LENGTH + " 字符");
            }
            overview = trimmed;
        }

        List<SummaryContent.Chapter> chapters = existing.chapters() != null ? existing.chapters() : List.of();
        if (request.chapters() != null && !request.chapters().isEmpty()) {
            Map<String, UpdateSummaryRequest.ChapterEdit> editById = new HashMap<>();
            for (UpdateSummaryRequest.ChapterEdit edit : request.chapters()) {
                if (edit.id() == null || edit.id().isBlank()) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "章节 ID 不能为空");
                }
                String title = edit.title() != null ? edit.title().trim() : "";
                String summaryText = edit.summary() != null ? edit.summary().trim() : "";
                if (title.isEmpty() || title.length() > MAX_CHAPTER_TITLE_LENGTH) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "章节标题不能为空且不超过 " + MAX_CHAPTER_TITLE_LENGTH + " 字符");
                }
                if (summaryText.isEmpty() || summaryText.length() > MAX_CHAPTER_SUMMARY_LENGTH) {
                    throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "章节简介不能为空且不超过 " + MAX_CHAPTER_SUMMARY_LENGTH + " 字符");
                }
                editById.put(edit.id().trim(), new UpdateSummaryRequest.ChapterEdit(edit.id().trim(), title, summaryText));
            }
            List<SummaryContent.Chapter> updatedChapters = new ArrayList<>(chapters.size());
            Set<String> matchedIds = new HashSet<>();
            for (SummaryContent.Chapter ch : chapters) {
                UpdateSummaryRequest.ChapterEdit edit = editById.get(ch.id());
                if (edit != null) {
                    matchedIds.add(ch.id());
                    updatedChapters.add(new SummaryContent.Chapter(
                            ch.id(),
                            edit.title(),
                            edit.summary(),
                            ch.startSeqId(),
                            ch.endSeqId(),
                            ch.startMs(),
                            ch.endMs()));
                } else {
                    updatedChapters.add(ch);
                }
            }
            if (matchedIds.size() != editById.size()) {
                throw new BusinessException(ErrorCode.INVALID_ARGUMENT, "包含不存在的章节 ID");
            }
            chapters = List.copyOf(updatedChapters);
        }

        SummaryContent.FollowUps existingFollowUps = existing.followUps() != null
                ? existing.followUps()
                : new SummaryContent.FollowUps(List.of(), List.of());
        List<SummaryContent.ExplicitItem> explicitItems = existingFollowUps.explicitItems() != null
                ? existingFollowUps.explicitItems()
                : List.of();
        List<SummaryContent.ReviewClue> reviewClues = existingFollowUps.reviewClues() != null
                ? existingFollowUps.reviewClues()
                : List.of();

        if (request.deletedFollowUpIds() != null && !request.deletedFollowUpIds().isEmpty()) {
            Set<String> deleteSet = new HashSet<>();
            for (String id : request.deletedFollowUpIds()) {
                if (id != null && !id.isBlank()) {
                    deleteSet.add(id.trim());
                }
            }
            if (!deleteSet.isEmpty()) {
                explicitItems = explicitItems.stream()
                        .filter(item -> !deleteSet.contains(item.id()))
                        .toList();
                reviewClues = reviewClues.stream()
                        .filter(clue -> !deleteSet.contains(clue.id()))
                        .toList();
            }
        }

        return new SummaryContent(
                overview,
                chapters,
                existing.topicGroups() != null ? existing.topicGroups() : List.of(),
                new SummaryContent.FollowUps(explicitItems, reviewClues));
    }

    private InterviewRecord requireActiveInterview(Long interviewId) {
        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return record;
    }

    static SmartSummaryView toView(InterviewRecord record, InterviewSummary summary) {
        int transcriptVersion = record.getTranscriptVersion() != null ? record.getTranscriptVersion() : 0;
        if (summary == null) {
            return new SmartSummaryView(
                    record.getId(),
                    SummaryStatus.NOT_GENERATED,
                    false,
                    null,
                    transcriptVersion,
                    null,
                    false,
                    null,
                    false,
                    0,
                    null,
                    null,
                    null,
                    null);
        }
        boolean hasContent = summary.getContentJson() != null;
        Integer sourceVersion = summary.getSourceTranscriptVersion();
        boolean stale = hasContent && sourceVersion != null && !sourceVersion.equals(transcriptVersion);
        return new SmartSummaryView(
                record.getId(),
                summary.getStatus() != null ? summary.getStatus() : SummaryStatus.NOT_GENERATED,
                hasContent,
                summary.getContentJson(),
                transcriptVersion,
                sourceVersion,
                stale,
                summary.getPromptVersion(),
                Boolean.TRUE.equals(summary.getManuallyModified()),
                summary.getSummaryVersion() != null ? summary.getSummaryVersion() : 0,
                summary.getActiveJobId(),
                summary.getLastErrorMessage(),
                summary.getGeneratedAt(),
                summary.getUpdatedAt());
    }

    private record DispatchPlan(Long jobIdToDispatch, GenerateSummaryResponse response) {
        static DispatchPlan dispatched(Long jobId) {
            return new DispatchPlan(jobId, null);
        }

        static DispatchPlan alreadyRunning(Long jobId) {
            return new DispatchPlan(null, new GenerateSummaryResponse(
                    jobId, SummaryStatus.GENERATING, false, true, null));
        }

        static DispatchPlan reused(SmartSummaryView view) {
            return new DispatchPlan(null, new GenerateSummaryResponse(
                    null, SummaryStatus.READY, true, false, view));
        }
    }
}
