package com.interviewreplay.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.controller.SummaryController;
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
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import com.interviewreplay.pipeline.PipelineStore;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

class SummaryServiceAndExportTest {

    private TestStore store;
    private AnalysisDispatcher dispatcher;
    private SummaryService summaryService;
    private SummaryController summaryController;

    @BeforeEach
    void setUp() {
        store = new TestStore();
        dispatcher = mock(AnalysisDispatcher.class);
        summaryService = new SummaryService(store, dispatcher, noopTxManager());
        summaryController = new SummaryController(summaryService);
    }

    @Test
    void getSummaryReturnsNotGeneratedWhenAbsentAndDerivesStaleFlag() {
        InterviewRecord record = seedReadyInterview(2);

        SmartSummaryView empty = summaryService.getSummary(record.getId());
        assertThat(empty.status()).isEqualTo(SummaryStatus.NOT_GENERATED);
        assertThat(empty.hasContent()).isFalse();
        assertThat(empty.summaryStale()).isFalse();

        seedReadySummary(record.getId(), 2, false, 1);
        SmartSummaryView fresh = summaryService.getSummary(record.getId());
        assertThat(fresh.hasContent()).isTrue();
        assertThat(fresh.summaryStale()).isFalse();

        record.setTranscriptVersion(3);
        SmartSummaryView stale = summaryService.getSummary(record.getId());
        assertThat(stale.summaryStale()).isTrue();
        assertThat(stale.sourceTranscriptVersion()).isEqualTo(2);
        assertThat(stale.transcriptVersion()).isEqualTo(3);
    }

    @Test
    void generateSummaryHandlesReuseForceRegenerateConcurrencyAndOverwriteVersionCheck() {
        InterviewRecord record = seedReadyInterview(2);

        // 1. First trigger -> dispatches job (HTTP 202)
        var firstResp = summaryController.generateSummary(
                record.getId(), new GenerateSummaryRequest(false, false, null));
        assertThat(firstResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        GenerateSummaryResponse firstBody = firstResp.getBody().data();
        assertThat(firstBody.jobId()).isNotNull();
        assertThat(firstBody.reused()).isFalse();
        assertThat(firstBody.alreadyRunning()).isFalse();
        verify(dispatcher, times(1)).dispatchSummaryJob(firstBody.jobId(), record.getId());

        // 2. Concurrent duplicate trigger while GENERATING -> returns same jobId (no second dispatch)
        var dupResp = summaryController.generateSummary(
                record.getId(), new GenerateSummaryRequest(true, true, 0));
        assertThat(dupResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(dupResp.getBody().data().alreadyRunning()).isTrue();
        assertThat(dupResp.getBody().data().jobId()).isEqualTo(firstBody.jobId());
        verify(dispatcher, times(1)).dispatchSummaryJob(any(), any());

        // 3. Complete job and seed READY summary at version 2
        store.findJobById(firstBody.jobId()).setStatus(JobStatus.SUCCEEDED);
        seedReadySummary(record.getId(), 2, false, 1);

        // 4. Non-force repeat -> HTTP 200 same-session reuse, zero dispatch
        var reuseResp = summaryController.generateSummary(
                record.getId(), new GenerateSummaryRequest(false, false, null));
        assertThat(reuseResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reuseResp.getBody().data().reused()).isTrue();
        assertThat(reuseResp.getBody().data().summary().content().overview()).isEqualTo("原始总结");
        verify(dispatcher, times(1)).dispatchSummaryJob(any(), any());

        // 5. Force regenerate -> bypasses reuse and dispatches new job
        var forceResp = summaryController.generateSummary(
                record.getId(), new GenerateSummaryRequest(true, false, null));
        assertThat(forceResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(forceResp.getBody().data().reused()).isFalse();
        verify(dispatcher, times(2)).dispatchSummaryJob(any(), any());

        // 6. Mark manually modified at summaryVersion=3 -> requires confirmedOverwrite + matching expectedSummaryVersion
        store.findJobById(forceResp.getBody().data().jobId()).setStatus(JobStatus.SUCCEEDED);
        seedReadySummary(record.getId(), 2, true, 3);

        assertThatThrownBy(() -> summaryService.generateSummary(
                record.getId(), new GenerateSummaryRequest(true, false, 3)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);

        // Confirmed overwrite with stale/missing expectedSummaryVersion -> 40901 INVALID_STATE
        assertThatThrownBy(() -> summaryService.generateSummary(
                record.getId(), new GenerateSummaryRequest(true, true, 2)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        assertThatThrownBy(() -> summaryService.generateSummary(
                record.getId(), new GenerateSummaryRequest(true, true, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        // Confirmed overwrite with exact expectedSummaryVersion=3 -> succeeds and preserves old content while generating
        GenerateSummaryResponse confirmedResp = summaryService.generateSummary(
                record.getId(), new GenerateSummaryRequest(true, true, 3));
        assertThat(confirmedResp.status()).isEqualTo(SummaryStatus.GENERATING);
        assertThat(store.findSummaryByInterviewId(record.getId()).getContentJson().overview()).isEqualTo("原始总结");
    }

    @Test
    void updateSummaryEditsOverviewChaptersDeletesFollowUpsAndEnforcesVersionGuards() {
        InterviewRecord record = seedReadyInterview(2);
        seedReadySummary(record.getId(), 2, false, 1);

        SmartSummaryView updated = summaryService.updateSummary(
                record.getId(),
                new UpdateSummaryRequest(
                        1,
                        "人工修改后的总结",
                        List.of(new UpdateSummaryRequest.ChapterEdit("ch-1", "新标题", "新简介")),
                        List.of("clue-1")));

        assertThat(updated.manuallyModified()).isTrue();
        assertThat(updated.summaryVersion()).isEqualTo(2);
        assertThat(updated.content().overview()).isEqualTo("人工修改后的总结");
        // Chapter anchor and timestamps preserved
        assertThat(updated.content().chapters().get(0).title()).isEqualTo("新标题");
        assertThat(updated.content().chapters().get(0).startSeqId()).isEqualTo(1);
        assertThat(updated.content().chapters().get(0).endMs()).isEqualTo(300000L);
        // Deleted follow-up removed, explicit item kept
        assertThat(updated.content().followUps().reviewClues()).isEmpty();
        assertThat(updated.content().followUps().explicitItems()).hasSize(1);

        // Stale expectedSummaryVersion rejected
        assertThatThrownBy(() -> summaryService.updateSummary(
                record.getId(), new UpdateSummaryRequest(1, "冲突写入", null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        // Edit while GENERATING rejected
        store.findSummaryByInterviewId(record.getId()).setStatus(SummaryStatus.GENERATING);
        assertThatThrownBy(() -> summaryService.updateSummary(
                record.getId(), new UpdateSummaryRequest(2, "生成期写入", null, null)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void exportServiceRendersSmartSummaryAndOmitsDeletedFollowUps() {
        InterviewService interviewService = mock(InterviewService.class);
        InterviewQaMapper qaMapper = mock(InterviewQaMapper.class);
        InterviewSummaryMapper summaryMapper = mock(InterviewSummaryMapper.class);

        InterviewRecord record = new InterviewRecord();
        record.setId(10L);
        record.setCompany("字节跳动");
        record.setPosition("Java 后端");
        record.setRoundName("一面");
        record.setInterviewType(InterviewType.TECH_JOB);
        record.setResultStatus(ResultStatus.PENDING);
        record.setSummaryNotes("个人复盘笔记内容");
        record.setInterviewTime(LocalDateTime.of(2026, 12, 1, 14, 0));

        InterviewSummary summary = new InterviewSummary();
        summary.setInterviewId(10L);
        summary.setStatus(SummaryStatus.READY);
        summary.setContentJson(new SummaryContent(
                "本场聚焦并发与缓存架构。",
                List.of(new SummaryContent.Chapter("ch-1", "项目与并发深挖", "考察线程池与锁", 1, 10, 0L, 600000L)),
                List.of(new SummaryContent.TopicGroup("Java并发", List.of("线程池", "锁机制"))),
                new SummaryContent.FollowUps(
                        List.of(new SummaryContent.ExplicitItem("exp-1", "确认实习时间", 10, 10, 590000L, 600000L)),
                        List.of())));

        when(interviewService.requireActiveInterview(10L)).thenReturn(record);
        when(qaMapper.selectList(any())).thenReturn(List.of());
        when(summaryMapper.selectOne(any())).thenReturn(summary);

        ExportService exportService = new ExportService(interviewService, qaMapper, summaryMapper);
        String md = exportService.exportMarkdown(10L).content();

        assertThat(md).contains("## 智能摘要");
        assertThat(md).contains("### 面试总结");
        assertThat(md).contains("本场聚焦并发与缓存架构。");
        assertThat(md).contains("**00:00 - 10:00｜项目与并发深挖**：考察线程池与锁");
        assertThat(md).contains("**Java并发**：线程池、锁机制");
        assertThat(md).contains("确认实习时间");
        assertThat(md).doesNotContain("**复习线索**");
        assertThat(md).contains("个人复盘笔记内容");
    }

    @Test
    void cleanupServiceDeletesInterviewSummaryRows() {
        InterviewRecordMapper recordMapper = mock(InterviewRecordMapper.class);
        AnalysisJobMapper jobMapper = mock(AnalysisJobMapper.class);
        TranscriptSegmentMapper segMapper = mock(TranscriptSegmentMapper.class);
        InterviewQaMapper qaMapper = mock(InterviewQaMapper.class);
        InterviewSummaryMapper summaryMapper = mock(InterviewSummaryMapper.class);
        AudioStorageService storage = mock(AudioStorageService.class);

        InterviewCleanupService cleanupService = new InterviewCleanupService(
                recordMapper, jobMapper, segMapper, qaMapper, summaryMapper, storage);

        InterviewRecord deleted = new InterviewRecord();
        deleted.setId(88L);
        deleted.setDeleted(true);

        boolean ok = cleanupService.cleanupDeletedInterview(deleted);
        assertThat(ok).isTrue();
        verify(summaryMapper, times(1)).delete(any());
        verify(storage, never()).deleteIfExists(any());
    }

    private InterviewRecord seedReadyInterview(int transcriptVersion) {
        InterviewRecord record = new InterviewRecord();
        record.setId(1L);
        record.setInterviewType(InterviewType.TECH_JOB);
        record.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        record.setTranscriptVersion(transcriptVersion);
        record.setDeleted(false);
        store.interviews.put(record.getId(), record);

        TranscriptSegment seg = new TranscriptSegment();
        seg.setSeqId(1);
        seg.setStartMs(0L);
        seg.setEndMs(5000L);
        seg.setSpeakerId("0");
        seg.setEditedText("测试句子");
        seg.setStatus(SegmentStatus.ACTIVE);
        store.segments.put(record.getId(), List.of(seg));
        return record;
    }

    private void seedReadySummary(Long interviewId, int sourceVersion, boolean manuallyModified, int summaryVersion) {
        InterviewSummary summary = store.lockOrInitSummary(interviewId);
        summary.setStatus(SummaryStatus.READY);
        summary.setActiveJobId(null);
        summary.setSourceTranscriptVersion(sourceVersion);
        summary.setPromptVersion(DeepSeekLlmClient.SUMMARY_PROMPT_VERSION);
        summary.setManuallyModified(manuallyModified);
        summary.setSummaryVersion(summaryVersion);
        summary.setContentJson(new SummaryContent(
                "原始总结",
                List.of(new SummaryContent.Chapter("ch-1", "开场与项目", "简介", 1, 10, 0L, 300000L)),
                List.of(new SummaryContent.TopicGroup("数据库", List.of("索引", "事务"))),
                new SummaryContent.FollowUps(
                        List.of(new SummaryContent.ExplicitItem("exp-1", "确认到岗时间", 10, 10, 290000L, 300000L)),
                        List.of(new SummaryContent.ReviewClue("clue-1", "复习间隙锁", "回答不完整", 5, 6, 120000L, 150000L)))));
    }

    private static AbstractPlatformTransactionManager noopTxManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };
    }

    private static final class TestStore implements PipelineStore {
        final Map<Long, InterviewRecord> interviews = new ConcurrentHashMap<>();
        final Map<Long, List<TranscriptSegment>> segments = new ConcurrentHashMap<>();
        final Map<Long, AnalysisJob> jobs = new ConcurrentHashMap<>();
        final Map<Long, InterviewSummary> summaries = new ConcurrentHashMap<>();
        final AtomicLong jobSeq = new AtomicLong(100);

        @Override
        public InterviewRecord findActiveInterview(Long interviewId) {
            InterviewRecord r = interviews.get(interviewId);
            return (r == null || Boolean.TRUE.equals(r.getDeleted())) ? null : r;
        }

        @Override
        public List<TranscriptSegment> listTranscriptSegments(Long interviewId) {
            return segments.getOrDefault(interviewId, List.of());
        }

        @Override
        public void insertJob(AnalysisJob job) {
            if (job.getId() == null) {
                job.setId(jobSeq.getAndIncrement());
            }
            jobs.put(job.getId(), job);
        }

        @Override
        public AnalysisJob findJobById(Long jobId) {
            return jobs.get(jobId);
        }

        @Override
        public InterviewSummary findSummaryByInterviewId(Long interviewId) {
            return summaries.get(interviewId);
        }

        @Override
        public InterviewSummary lockOrInitSummary(Long interviewId) {
            return summaries.computeIfAbsent(interviewId, id -> {
                InterviewSummary s = new InterviewSummary();
                s.setId(id);
                s.setInterviewId(id);
                s.setStatus(SummaryStatus.NOT_GENERATED);
                s.setManuallyModified(false);
                s.setSummaryVersion(0);
                return s;
            });
        }

        @Override
        public boolean beginSummaryGeneration(Long interviewId, Long jobId) {
            InterviewSummary s = summaries.get(interviewId);
            if (s == null) {
                return false;
            }
            s.setStatus(SummaryStatus.GENERATING);
            s.setActiveJobId(jobId);
            s.setLastErrorMessage(null);
            return true;
        }

        @Override
        public boolean updateSummaryManualEdit(Long interviewId, int expectedSummaryVersion, SummaryContent updatedContent) {
            InterviewSummary s = summaries.get(interviewId);
            if (s == null || s.getStatus() == SummaryStatus.GENERATING || s.getSummaryVersion() != expectedSummaryVersion) {
                return false;
            }
            s.setContentJson(updatedContent);
            s.setManuallyModified(true);
            s.setSummaryVersion(expectedSummaryVersion + 1);
            return true;
        }

        // Unused methods for this unit test
        @Override public InterviewRecord findInterviewById(Long id) { return interviews.get(id); }
        @Override public boolean isInterviewDeleted(Long id) { return findActiveInterview(id) == null; }
        @Override public boolean casTransitionInterview(Long id, AnalysisStatus e, AnalysisStatus t, String m, boolean c) { return false; }
        @Override public boolean updateInterviewStatusIfNotDeleted(Long id, AnalysisStatus t, String m, boolean c) { return false; }
        @Override public boolean updateNormalizedAudioIfNotDeleted(Long id, String k, Long d) { return false; }
        @Override public boolean updateNormalizedAudioIfNotDeleted(Long id, Long j, Integer v, String k, Long d) { return false; }
        @Override public boolean clearNormalizedAudioKeyIfNotDeleted(Long id, Long j, Integer v) { return false; }
        @Override public boolean advanceToProofreadingIfNotDeleted(Long id, Long j, Integer v) { return false; }
        @Override public AnalysisJob findLatestJob(Long id) { return null; }
        @Override public List<AnalysisJob> findIncompleteJobs() { return List.of(); }
        @Override public boolean markJobRunning(Long j, JobStage s, LocalDateTime t) { return false; }
        @Override public boolean claimQueuedJob(Long j, JobStage s, LocalDateTime t) { return false; }
        @Override public Integer claimQueuedJobWithLease(Long j, JobStage s, LocalDateTime t, LocalDateTime l) { return null; }
        @Override public boolean renewJobLease(Long j, int v, LocalDateTime l) { return false; }
        @Override public List<AnalysisJob> findExpiredRunningJobs(LocalDateTime c, int l) { return List.of(); }
        @Override public boolean reclaimExpiredRunningJob(Long j, int v, LocalDateTime c, LocalDateTime r) { return false; }
        @Override public boolean markExpiredJobRecoveryExhausted(Long j, int v, LocalDateTime c, String m, LocalDateTime f) { return false; }
        @Override public boolean releaseRunningJobToQueued(Long j, String m) { return false; }
        @Override public boolean releaseRunningJobToQueued(Long j, Integer v, String m) { return false; }
        @Override public boolean markJobMqSent(Long j, String m, LocalDateTime t) { return false; }
        @Override public boolean recordJobMqSendAttempt(Long j, LocalDateTime t) { return false; }
        @Override public boolean markJobMqSendFailed(Long j, String m, LocalDateTime t) { return false; }
        @Override public List<AnalysisJob> findPendingMqJobsCreatedBefore(LocalDateTime c, int l) { return List.of(); }
        @Override public boolean markInterviewFailedIfLatestJob(Long id, Long j, AnalysisStatus s, String m) { return false; }
        @Override public boolean updateJobStage(Long j, JobStage s) { return false; }
        @Override public boolean updateJobStage(Long j, Integer v, JobStage s) { return false; }
        @Override public boolean updateJobExternalTaskId(Long j, String e) { return false; }
        @Override public boolean updateJobExternalTaskId(Long j, Integer v, String e) { return false; }
        @Override public boolean markJobSucceeded(Long j, Integer p, Integer c, LocalDateTime f) { return false; }
        @Override public boolean markJobSucceeded(Long j, Integer v, Integer p, Integer c, LocalDateTime f) { return false; }
        @Override public boolean markJobFailed(Long j, String m, LocalDateTime f) { return false; }
        @Override public boolean markJobFailed(Long j, Integer v, String m, LocalDateTime f) { return false; }
        @Override public boolean markJobCancelled(Long j, LocalDateTime f) { return false; }
        @Override public InterviewRecord findLatestReusableSource(Long u, String m, Long s, Long e) { return null; }
        @Override public List<InterviewRecord> findReusableSources(Long u, String m, Long s, Long e, int l) { return List.of(); }
        @Override public boolean saveReusedTranscriptAndCompleteIfNotDeleted(Long id, Long j, String k, Long d, List<TranscriptSegment> s, LocalDateTime f) { return false; }
        @Override public boolean saveReusedTranscriptAndCompleteIfNotDeleted(Long id, Long j, Integer v, String k, Long d, List<TranscriptSegment> s, LocalDateTime f) { return false; }
        @Override public boolean saveReusedRawTranscriptForProofreadIfNotDeleted(Long id, Long j, String k, Long d, List<TranscriptSegment> s) { return false; }
        @Override public boolean saveReusedRawTranscriptForProofreadIfNotDeleted(Long id, Long j, Integer v, String k, Long d, List<TranscriptSegment> s) { return false; }
        @Override public boolean saveTranscriptSegmentsIfNotDeleted(Long id, Long j, List<TranscriptSegment> s) { return false; }
        @Override public boolean saveTranscriptSegmentsIfNotDeleted(Long id, Long j, Integer v, List<TranscriptSegment> s) { return false; }
        @Override public boolean applyProofreadPatchesIfNotDeleted(Long id, Long j, List<com.interviewreplay.integration.llm.TranscriptPatch> p, Integer pt, Integer ct, LocalDateTime f) { return false; }
        @Override public boolean applyProofreadPatchesIfNotDeleted(Long id, Long j, Integer v, List<com.interviewreplay.integration.llm.TranscriptPatch> p, Integer pt, Integer ct, LocalDateTime f) { return false; }
        @Override public boolean atomicallyReplaceQasIfNotDeleted(Long id, Long j, int tv, List<com.interviewreplay.entity.InterviewQa> q, Integer pt, Integer ct, LocalDateTime f) { return false; }
        @Override public boolean atomicallyReplaceQasIfNotDeleted(Long id, Long j, Integer v, int tv, List<com.interviewreplay.entity.InterviewQa> q, Integer pt, Integer ct, LocalDateTime f) { return false; }
    }
}
