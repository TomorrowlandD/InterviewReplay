package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.service.TranscriptService;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.llm.ExtractedQa;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.QaExtractResult;
import com.interviewreplay.integration.llm.TranscriptPromptLine;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stage 2 async executor:
 * Extracts structured QAs from transcript via LLM, strictly validates structure and seq_id anchors,
 * backfills millisecond timestamps from transcript segments, and atomically replaces old QAs
 * in a single DB transaction (preserving old QAs and user notes on any failure).
 */
@Component
public class StageTwoExecutor {

    private static final Logger log = LoggerFactory.getLogger(StageTwoExecutor.class);
    private static final int MAX_QUESTION_LENGTH = 512;
    private static final int MAX_ERROR_LENGTH = 1024;

    private final PipelineStore store;
    private final LlmClient llmClient;
    private final TransactionTemplate transactionTemplate;
    private final JobLeaseHeartbeatManager heartbeatManager;

    public StageTwoExecutor(
            PipelineStore store,
            LlmClient llmClient,
            PlatformTransactionManager transactionManager) {
        this(store, llmClient, transactionManager, null);
    }

    @Autowired
    public StageTwoExecutor(
            PipelineStore store,
            LlmClient llmClient,
            PlatformTransactionManager transactionManager,
            JobLeaseHeartbeatManager heartbeatManager) {
        this.store = store;
        this.llmClient = llmClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.heartbeatManager = heartbeatManager;
    }

    public void executeExtractQa(Long jobId) {
        executeExtractQa(jobId, false, null);
    }

    public void executeExtractQa(Long jobId, boolean rethrowRetryable) {
        executeExtractQa(jobId, rethrowRetryable, null);
    }

    public void executeExtractQa(Long jobId, boolean rethrowRetryable, Integer expectedVersion) {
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
                boolean started = store.markJobRunning(jobId, JobStage.EXTRACTING, LocalDateTime.now());
                if (!started || shouldAbort(interviewId, jobId, null)) {
                    return;
                }
            } else if (shouldAbort(interviewId, jobId, expectedVersion)) {
                return;
            }

            List<TranscriptSegment> segments = store.listTranscriptSegments(interviewId);
            if (segments == null || segments.isEmpty()) {
                throw new IllegalStateException("逐字稿为空，无法提取结构化问答");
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
                throw new IllegalStateException("无有效逐字稿句子，无法提取结构化问答");
            }

            InterviewRecord record = store.findActiveInterview(interviewId);
            if (record == null) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            InterviewType interviewType = InterviewType.orDefault(record.getInterviewType());
            Map<String, String> speakerMapping = record.getSpeakerMappingJson();

            // Old QAs remain completely untouched and readable while LLM is running.
            QaExtractResult extractResult = (interviewType == InterviewType.TECH_JOB
                    && (speakerMapping == null || speakerMapping.isEmpty()))
                    ? llmClient.extractQaList(promptLines)
                    : llmClient.extractQaList(promptLines, interviewType, speakerMapping);
            List<InterviewQa> validatedQas = validateAndBuildQas(
                    interviewId, extractResult, segmentBySeqId, effectiveEndMsBySeqId);

            int inputTranscriptVersion = job.getInputTranscriptVersion() != null
                    ? job.getInputTranscriptVersion()
                    : 0;

            boolean replaced = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                boolean ok = store.atomicallyReplaceQasIfNotDeleted(
                        interviewId,
                        jobId,
                        expectedVersion,
                        inputTranscriptVersion,
                        validatedQas,
                        extractResult.promptTokens(),
                        extractResult.completionTokens(),
                        LocalDateTime.now());
                if (!ok) {
                    status.setRollbackOnly();
                }
                return ok;
            }));
            if (!replaced && store.isInterviewDeleted(interviewId)) {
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

    private List<InterviewQa> validateAndBuildQas(
            Long interviewId,
            QaExtractResult result,
            Map<Integer, TranscriptSegment> segmentBySeqId,
            Map<Integer, Long> effectiveEndMsBySeqId) {
        if (result == null) {
            throw new IllegalStateException("问答提取返回空结果");
        }
        if ("length".equalsIgnoreCase(result.finishReason())) {
            throw new IllegalStateException("大模型输出被截断（finish_reason=length），请重试");
        }
        if (result.items() == null || result.items().isEmpty()) {
            throw new IllegalStateException("问答提取未生成任何有效问答条目");
        }

        List<InterviewQa> qas = new ArrayList<>(result.items().size());
        int sortOrder = 1;
        for (ExtractedQa item : result.items()) {
            if (item == null) {
                throw new IllegalStateException("问答提取结果包含空条目");
            }
            if (item.category() == null) {
                throw new IllegalStateException("问答条目缺少合法分类");
            }
            if (item.question() == null || item.question().isBlank()) {
                throw new IllegalStateException("问答条目缺少提问内容");
            }
            if (item.startSeqId() > item.endSeqId()) {
                throw new IllegalStateException(
                        "问答锚点顺序非法: startSeqId=" + item.startSeqId() + ", endSeqId=" + item.endSeqId());
            }
            TranscriptSegment startSeg = segmentBySeqId.get(item.startSeqId());
            TranscriptSegment endSeg = segmentBySeqId.get(item.endSeqId());
            if (startSeg == null || endSeg == null) {
                throw new IllegalStateException(
                        "问答锚点不存在于逐字稿中: startSeqId=" + item.startSeqId() + ", endSeqId=" + item.endSeqId());
            }

            String question = item.question().trim();
            if (question.length() > MAX_QUESTION_LENGTH) {
                question = question.substring(0, MAX_QUESTION_LENGTH);
            }

            InterviewQa qa = new InterviewQa();
            qa.setInterviewId(interviewId);
            qa.setSortOrder(sortOrder++);
            qa.setCategory(item.category());
            qa.setQuestion(question);
            qa.setAnswerSummary(item.answerSummary());
            qa.setStartSeqId(item.startSeqId());
            qa.setEndSeqId(item.endSeqId());
            qa.setStartMs(startSeg.getStartMs());
            qa.setEndMs(effectiveEndMsBySeqId.getOrDefault(endSeg.getSeqId(), endSeg.getEndMs()));
            qa.setIsStarred(false);
            qa.setMasteryStatus(MasteryStatus.TODO);
            qa.setSource(QaSource.AI);
            qas.add(qa);
        }
        return qas;
    }

    private void handleFailure(Long interviewId, Long jobId, Integer expectedVersion, Exception ex) {
        if (shouldAbort(interviewId, jobId, expectedVersion)) {
            return;
        }
        String message = sanitizeErrorMessage(ex);
        log.warn("StageTwoExecutor failed: interviewId={}, jobId={}, reason={}", interviewId, jobId, message);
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
            // Keep existing QAs, user notes, qa_count, qa_source_version, qa_manually_modified intact.
            store.updateInterviewStatusIfNotDeleted(interviewId, AnalysisStatus.EXTRACT_FAILED, message, false);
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
            log.warn("StageTwoExecutor lost execution ownership: jobId={}, expectedVersion={}, actualStatus={}, actualVersion={}",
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

    private static String sanitizeErrorMessage(Exception ex) {
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank()) {
            msg = ex.getClass().getSimpleName();
        }
        return msg.length() <= MAX_ERROR_LENGTH ? msg : msg.substring(0, MAX_ERROR_LENGTH);
    }
}
