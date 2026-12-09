package com.interviewreplay.pipeline;

import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.integration.llm.DeepSeekLlmClient;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.SummaryGenerateResult;
import com.interviewreplay.integration.llm.TranscriptPromptLine;
import com.interviewreplay.service.TranscriptService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Independent async executor for Smart Summary generation (GENERATE_SUMMARY).
 * Shares confirmed transcript with StageTwoExecutor, runs in isolation from InterviewRecord.analysisStatus,
 * enforces strict chapter interval validation, protects existing summaries on failure or transcript version drift,
 * and guarantees active_job_id / GENERATING state always terminates cleanly.
 */
@Component
public class SummaryExecutor {

    private static final Logger log = LoggerFactory.getLogger(SummaryExecutor.class);
    private static final int MAX_OVERVIEW_LENGTH = 1000;
    private static final int MAX_CHAPTER_TITLE_LENGTH = 128;
    private static final int MAX_CHAPTER_SUMMARY_LENGTH = 500;
    private static final int MAX_ERROR_LENGTH = 1024;
    static final String ABORTED_BEFORE_LLM_REASON = "生成前逐字稿已更新，本次摘要任务已中止";
    static final String ABORTED_AFTER_LLM_REASON = "生成期间逐字稿已更新，已保留原有摘要";

    private final PipelineStore store;
    private final LlmClient llmClient;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;
    private final JobLeaseHeartbeatManager heartbeatManager;

    public SummaryExecutor(
            PipelineStore store,
            LlmClient llmClient,
            PlatformTransactionManager transactionManager) {
        this(store, llmClient, transactionManager, null);
    }

    @Autowired
    public SummaryExecutor(
            PipelineStore store,
            LlmClient llmClient,
            PlatformTransactionManager transactionManager,
            JobLeaseHeartbeatManager heartbeatManager) {
        this.store = store;
        this.llmClient = llmClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate = new TransactionTemplate(transactionManager);
        this.readOnlyTransactionTemplate.setReadOnly(true);
        this.readOnlyTransactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.heartbeatManager = heartbeatManager;
    }

    public void executeGenerateSummary(Long jobId) {
        executeGenerateSummary(jobId, false, null);
    }

    public void executeGenerateSummary(Long jobId, boolean rethrowRetryable) {
        executeGenerateSummary(jobId, rethrowRetryable, null);
    }

    public void executeGenerateSummary(Long jobId, boolean rethrowRetryable, Integer expectedVersion) {
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return;
        }
        Long interviewId = job.getInterviewId();
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }

        registerHeartbeat(jobId, expectedVersion);
        try {
            if (expectedVersion == null) {
                boolean started = store.markJobRunning(jobId, JobStage.SUMMARIZING, LocalDateTime.now());
                if (!started || shouldAbort(interviewId, jobId, null)) {
                    return;
                }
            } else if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return;
            }

            int inputTranscriptVersion = job.getInputTranscriptVersion() != null
                    ? job.getInputTranscriptVersion()
                    : 0;

            InputSnapshot snapshot = readOnlyTransactionTemplate.execute(status -> {
                InterviewRecord record = store.findActiveInterview(interviewId);
                if (record == null) {
                    return InputSnapshot.ofDeleted();
                }
                InterviewSummary summary = store.findSummaryByInterviewId(interviewId);
                if (summary == null || !jobId.equals(summary.getActiveJobId())) {
                    return InputSnapshot.ofLostOwnership();
                }
                int currentVersion = record.getTranscriptVersion() != null ? record.getTranscriptVersion() : 0;
                int baseSummaryVersion = summary.getSummaryVersion() != null ? summary.getSummaryVersion() : 0;
                boolean hasExistingContent = summary.getContentJson() != null;
                List<TranscriptSegment> segments = store.listTranscriptSegments(interviewId);
                return new InputSnapshot(
                        false,
                        false,
                        InterviewType.orDefault(record.getInterviewType()),
                        record.getSpeakerMappingJson(),
                        currentVersion,
                        baseSummaryVersion,
                        hasExistingContent,
                        segments);
            });

            if (snapshot == null || snapshot.deleted()) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            if (snapshot.lostOwnership()) {
                log.info("SummaryExecutor aborted because active_job_id no longer matches jobId={}", jobId);
                return;
            }
            if (snapshot.currentTranscriptVersion() != inputTranscriptVersion) {
                log.info("SummaryExecutor skipping LLM call for stale jobId={} (inputVersion={}, currentVersion={})",
                        jobId, inputTranscriptVersion, snapshot.currentTranscriptVersion());
                abortStaleSummaryJob(interviewId, jobId, snapshot.hasExistingContent(), ABORTED_BEFORE_LLM_REASON);
                return;
            }

            List<TranscriptSegment> segments = snapshot.segments();
            if (segments == null || segments.isEmpty()) {
                throw new IllegalStateException("逐字稿为空，无法生成智能摘要");
            }

            Map<Integer, TranscriptSegment> segmentBySeqId = new HashMap<>(segments.size());
            Map<Integer, Long> effectiveEndMsBySeqId = TranscriptService.computeEffectiveEndMsMap(segments);
            List<TranscriptPromptLine> promptLines = new ArrayList<>(segments.size());
            for (TranscriptSegment seg : segments) {
                if (!TranscriptService.isActive(seg)) {
                    continue;
                }
                segmentBySeqId.put(seg.getSeqId(), seg);
                promptLines.add(new TranscriptPromptLine(seg.getSeqId(), seg.getSpeakerId(), seg.getEditedText()));
            }
            if (promptLines.isEmpty()) {
                throw new IllegalStateException("无有效逐字稿句子，无法生成智能摘要");
            }

            // Old summary remains untouched and readable while LLM is running.
            SummaryGenerateResult rawResult = llmClient.generateSummary(
                    promptLines, snapshot.interviewType(), snapshot.speakerMapping());
            SummaryContent validatedContent = validateAndBuildContent(
                    rawResult, segmentBySeqId, effectiveEndMsBySeqId);
            String promptVersion = rawResult.promptVersion() != null && !rawResult.promptVersion().isBlank()
                    ? rawResult.promptVersion()
                    : DeepSeekLlmClient.SUMMARY_PROMPT_VERSION;

            CommitOutcome outcome = transactionTemplate.execute(status -> {
                InterviewRecord latestRecord = store.findActiveInterview(interviewId);
                if (latestRecord == null) {
                    store.markJobCancelled(jobId, LocalDateTime.now());
                    return CommitOutcome.DELETED;
                }
                InterviewSummary latestSummary = store.findSummaryByInterviewId(interviewId);
                if (latestSummary == null || !jobId.equals(latestSummary.getActiveJobId())) {
                    status.setRollbackOnly();
                    return CommitOutcome.LOST_OWNERSHIP;
                }

                int latestTranscriptVersion = latestRecord.getTranscriptVersion() != null
                        ? latestRecord.getTranscriptVersion()
                        : 0;
                if (latestTranscriptVersion != inputTranscriptVersion && latestSummary.getContentJson() != null) {
                    // Transcript changed during LLM run and an old summary already exists:
                    // do not overwrite existing summary; terminate job cleanly and restore READY.
                    store.markJobCancelled(jobId, LocalDateTime.now());
                    store.abortSummaryGenerationIfActiveJob(interviewId, jobId, SummaryStatus.READY);
                    return CommitOutcome.ABORTED_STALE_PRESERVED_OLD;
                }

                boolean replaced = store.atomicallyReplaceSummaryIfNotDeleted(
                        interviewId,
                        jobId,
                        expectedVersion,
                        snapshot.baseSummaryVersion(),
                        inputTranscriptVersion,
                        promptVersion,
                        validatedContent,
                        rawResult.promptTokens(),
                        rawResult.completionTokens(),
                        LocalDateTime.now());
                if (!replaced) {
                    status.setRollbackOnly();
                    return CommitOutcome.LOST_OWNERSHIP;
                }
                return CommitOutcome.COMMITTED;
            });

            if (outcome == CommitOutcome.ABORTED_STALE_PRESERVED_OLD) {
                log.info("SummaryExecutor preserved existing summary because transcript updated during LLM run: "
                        + "interviewId={}, jobId={}, inputVersion={}", interviewId, jobId, inputTranscriptVersion);
            } else if (outcome == CommitOutcome.LOST_OWNERSHIP && store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
            }
        } catch (Exception ex) {
            if (rethrowRetryable && PipelineExceptionClassifier.isRetryable(ex)) {
                if (ex instanceof RetryablePipelineException retryable) {
                    throw retryable;
                }
                throw new RetryablePipelineException(sanitizeErrorMessage(ex), ex);
            }
            handleFailure(interviewId, jobId, expectedVersion, ex);
        } finally {
            unregisterHeartbeat(jobId, expectedVersion);
        }
    }

    public static SummaryContent validateAndBuildContent(
            SummaryGenerateResult result,
            Map<Integer, TranscriptSegment> segmentBySeqId,
            Map<Integer, Long> effectiveEndMsBySeqId) {
        if (result == null) {
            throw new IllegalStateException("智能摘要返回空结果");
        }
        if ("length".equalsIgnoreCase(result.finishReason())) {
            throw new IllegalStateException("大模型输出被截断（finish_reason=length），请重试");
        }
        if (result.overview() == null || result.overview().isBlank()) {
            throw new IllegalStateException("智能摘要缺少面试总结内容");
        }
        String overview = truncate(result.overview().trim(), MAX_OVERVIEW_LENGTH);

        if (result.chapters() == null || result.chapters().isEmpty()) {
            throw new IllegalStateException("智能摘要未生成任何有效章节");
        }

        List<SummaryGenerateResult.RawChapter> sortedRawChapters = new ArrayList<>(result.chapters());
        for (SummaryGenerateResult.RawChapter ch : sortedRawChapters) {
            if (ch == null) {
                throw new IllegalStateException("智能摘要包含空章节条目");
            }
            if (ch.title() == null || ch.title().isBlank()) {
                throw new IllegalStateException("智能摘要章节缺少标题");
            }
            if (ch.summary() == null || ch.summary().isBlank()) {
                throw new IllegalStateException("智能摘要章节缺少简介");
            }
            if (ch.startSeqId() > ch.endSeqId()) {
                throw new IllegalStateException(
                        "章节锚点顺序非法: startSeqId=" + ch.startSeqId() + ", endSeqId=" + ch.endSeqId());
            }
            if (!segmentBySeqId.containsKey(ch.startSeqId()) || !segmentBySeqId.containsKey(ch.endSeqId())) {
                throw new IllegalStateException(
                        "章节锚点不存在于逐字稿中: startSeqId=" + ch.startSeqId() + ", endSeqId=" + ch.endSeqId());
            }
        }

        sortedRawChapters.sort(Comparator
                .comparingInt(SummaryGenerateResult.RawChapter::startSeqId)
                .thenComparingInt(SummaryGenerateResult.RawChapter::endSeqId));

        List<SummaryContent.Chapter> chapters = new ArrayList<>(sortedRawChapters.size());
        Integer previousEndSeqId = null;
        int chapterIndex = 1;
        for (SummaryGenerateResult.RawChapter ch : sortedRawChapters) {
            if (previousEndSeqId != null && ch.startSeqId() <= previousEndSeqId) {
                throw new IllegalStateException(
                        "章节区间存在重叠或边界冲突: prevEndSeqId=" + previousEndSeqId + ", currStartSeqId=" + ch.startSeqId());
            }
            TranscriptSegment startSeg = segmentBySeqId.get(ch.startSeqId());
            TranscriptSegment endSeg = segmentBySeqId.get(ch.endSeqId());
            Long endMs = effectiveEndMsBySeqId.getOrDefault(endSeg.getSeqId(), endSeg.getEndMs());
            chapters.add(new SummaryContent.Chapter(
                    "ch-" + chapterIndex++,
                    truncate(ch.title().trim(), MAX_CHAPTER_TITLE_LENGTH),
                    truncate(ch.summary().trim(), MAX_CHAPTER_SUMMARY_LENGTH),
                    ch.startSeqId(),
                    ch.endSeqId(),
                    startSeg.getStartMs(),
                    endMs));
            previousEndSeqId = ch.endSeqId();
        }

        List<SummaryContent.TopicGroup> topicGroups = new ArrayList<>();
        if (result.topicGroups() != null) {
            for (SummaryGenerateResult.RawTopicGroup group : result.topicGroups()) {
                if (group == null || group.name() == null || group.name().isBlank() || group.points() == null) {
                    continue;
                }
                LinkedHashSet<String> dedup = new LinkedHashSet<>();
                for (String pt : group.points()) {
                    if (pt != null && !pt.isBlank()) {
                        dedup.add(pt.trim());
                    }
                }
                if (!dedup.isEmpty()) {
                    topicGroups.add(new SummaryContent.TopicGroup(group.name().trim(), List.copyOf(dedup)));
                }
            }
        }

        List<SummaryContent.ExplicitItem> explicitItems = new ArrayList<>();
        if (result.explicitItems() != null) {
            int idx = 1;
            for (SummaryGenerateResult.RawExplicitItem item : result.explicitItems()) {
                if (item == null || item.text() == null || item.text().isBlank()) {
                    continue;
                }
                ResolvedAnchor anchor = resolveOptionalAnchor(
                        item.startSeqId(), item.endSeqId(), segmentBySeqId, effectiveEndMsBySeqId, "明确事项");
                explicitItems.add(new SummaryContent.ExplicitItem(
                        "exp-" + idx++,
                        item.text().trim(),
                        anchor.startSeqId(),
                        anchor.endSeqId(),
                        anchor.startMs(),
                        anchor.endMs()));
            }
        }

        List<SummaryContent.ReviewClue> reviewClues = new ArrayList<>();
        if (result.reviewClues() != null) {
            int idx = 1;
            for (SummaryGenerateResult.RawReviewClue clue : result.reviewClues()) {
                if (clue == null || clue.text() == null || clue.text().isBlank()) {
                    continue;
                }
                if (clue.evidence() == null || clue.evidence().isBlank()) {
                    throw new IllegalStateException("复习线索缺少原文依据 evidence");
                }
                ResolvedAnchor anchor = resolveOptionalAnchor(
                        clue.startSeqId(), clue.endSeqId(), segmentBySeqId, effectiveEndMsBySeqId, "复习线索");
                reviewClues.add(new SummaryContent.ReviewClue(
                        "clue-" + idx++,
                        clue.text().trim(),
                        clue.evidence().trim(),
                        anchor.startSeqId(),
                        anchor.endSeqId(),
                        anchor.startMs(),
                        anchor.endMs()));
            }
        }

        return new SummaryContent(
                overview,
                List.copyOf(chapters),
                List.copyOf(topicGroups),
                new SummaryContent.FollowUps(List.copyOf(explicitItems), List.copyOf(reviewClues)));
    }

    private static ResolvedAnchor resolveOptionalAnchor(
            Integer rawStartSeqId,
            Integer rawEndSeqId,
            Map<Integer, TranscriptSegment> segmentBySeqId,
            Map<Integer, Long> effectiveEndMsBySeqId,
            String label) {
        Integer startSeqId = rawStartSeqId != null ? rawStartSeqId : rawEndSeqId;
        Integer endSeqId = rawEndSeqId != null ? rawEndSeqId : rawStartSeqId;
        if (startSeqId == null) {
            return new ResolvedAnchor(null, null, null, null);
        }
        if (startSeqId > endSeqId) {
            throw new IllegalStateException(
                    label + "锚点顺序非法: startSeqId=" + startSeqId + ", endSeqId=" + endSeqId);
        }
        TranscriptSegment startSeg = segmentBySeqId.get(startSeqId);
        TranscriptSegment endSeg = segmentBySeqId.get(endSeqId);
        if (startSeg == null || endSeg == null) {
            throw new IllegalStateException(
                    label + "锚点不存在于逐字稿中: startSeqId=" + startSeqId + ", endSeqId=" + endSeqId);
        }
        Long endMs = effectiveEndMsBySeqId.getOrDefault(endSeg.getSeqId(), endSeg.getEndMs());
        return new ResolvedAnchor(startSeqId, endSeqId, startSeg.getStartMs(), endMs);
    }

    private void abortStaleSummaryJob(
            Long interviewId,
            Long jobId,
            boolean hasExistingContent,
            String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            store.markJobCancelled(jobId, LocalDateTime.now());
            SummaryStatus restoreStatus = hasExistingContent ? SummaryStatus.READY : SummaryStatus.NOT_GENERATED;
            store.abortSummaryGenerationIfActiveJob(interviewId, jobId, restoreStatus);
        });
        log.info("SummaryExecutor aborted stale summary job: interviewId={}, jobId={}, reason={}",
                interviewId, jobId, reason);
    }

    private void handleFailure(Long interviewId, Long jobId, Integer expectedVersion, Exception ex) {
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }
        String message = sanitizeErrorMessage(ex);
        log.warn("SummaryExecutor failed: interviewId={}, jobId={}, reason={}", interviewId, jobId, message);
        transactionTemplate.executeWithoutResult(status -> {
            if (store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            if (expectedVersion == null && isJobCancelled(jobId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            boolean marked = store.markJobFailed(jobId, expectedVersion, message, LocalDateTime.now());
            if (!marked) {
                status.setRollbackOnly();
                return;
            }
            // Isolated failure: ONLY update interview_summary; NEVER touch interview_record.analysis_status.
            store.markSummaryFailedIfActiveJob(interviewId, jobId, message);
        });
    }

    private boolean shouldAbort(Long interviewId, Long jobId, Integer expectedVersion) {
        if (store.isInterviewDeleted(interviewId)) {
            store.markJobCancelled(jobId, LocalDateTime.now());
            return true;
        }
        AnalysisJob job = store.findJobById(jobId);
        if (job == null || job.getStatus() == JobStatus.CANCELLED) {
            return true;
        }
        if (expectedVersion != null
                && (job.getStatus() != JobStatus.RUNNING
                        || !expectedVersion.equals(job.getExecutionVersion()))) {
            log.warn("SummaryExecutor lost execution ownership: jobId={}, expectedVersion={}, actualStatus={}, actualVersion={}",
                    jobId, expectedVersion, job.getStatus(), job.getExecutionVersion());
            return true;
        }
        return false;
    }

    private void registerHeartbeat(Long jobId, Integer expectedVersion) {
        if (heartbeatManager != null && expectedVersion != null) {
            heartbeatManager.register(jobId, expectedVersion);
        }
    }

    private void unregisterHeartbeat(Long jobId, Integer expectedVersion) {
        if (heartbeatManager != null && expectedVersion != null) {
            heartbeatManager.unregister(jobId, expectedVersion);
        }
    }

    private boolean isJobCancelled(Long jobId) {
        AnalysisJob job = store.findJobById(jobId);
        return job == null || job.getStatus() == JobStatus.CANCELLED;
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static String sanitizeErrorMessage(Exception ex) {
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank()) {
            msg = ex.getClass().getSimpleName();
        }
        return msg.length() <= MAX_ERROR_LENGTH ? msg : msg.substring(0, MAX_ERROR_LENGTH);
    }

    private record InputSnapshot(
            boolean deleted,
            boolean lostOwnership,
            InterviewType interviewType,
            Map<String, String> speakerMapping,
            int currentTranscriptVersion,
            int baseSummaryVersion,
            boolean hasExistingContent,
            List<TranscriptSegment> segments) {
        static InputSnapshot ofDeleted() {
            return new InputSnapshot(true, false, null, null, 0, 0, false, List.of());
        }

        static InputSnapshot ofLostOwnership() {
            return new InputSnapshot(false, true, null, null, 0, 0, false, List.of());
        }
    }

    private record ResolvedAnchor(
            Integer startSeqId,
            Integer endSeqId,
            Long startMs,
            Long endMs) {
    }

    private enum CommitOutcome {
        COMMITTED,
        DELETED,
        LOST_OWNERSHIP,
        ABORTED_STALE_PRESERVED_OLD
    }
}
