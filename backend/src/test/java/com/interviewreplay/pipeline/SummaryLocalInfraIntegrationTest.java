package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.GenerateSummaryRequest;
import com.interviewreplay.entity.dto.GenerateSummaryResponse;
import com.interviewreplay.entity.dto.SmartSummaryView;
import com.interviewreplay.entity.dto.UpdateSummaryRequest;
import com.interviewreplay.integration.llm.ExtractedQa;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.QaExtractResult;
import com.interviewreplay.integration.llm.SummaryGenerateResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import com.interviewreplay.service.AnalysisPipelineService;
import com.interviewreplay.service.ExportService;
import com.interviewreplay.service.InterviewCleanupService;
import com.interviewreplay.service.SummaryService;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Tier 2 integration test on real local MySQL 8 + real Redis + real RocketMQ, with Mock LlmClient.
 * Verifies parallel QA + Smart Summary execution, fault isolation, row-lock concurrency dedup,
 * optimistic-lock manual editing, Markdown export, and physical cleanup.
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIf("isLocalInfraReachable")
@TestPropertySource(properties = {
        "spring.sql.init.mode=always",
        "analysis.dispatcher.mode=rocketmq",
        "analysis.dedup.enabled=false",
        "analysis.rate-limit.enabled=true",
        "analysis.rate-limit.key-prefix=rl-summary-it",
        "analysis.rate-limit.egress.llm-capacity=20",
        "analysis.rate-limit.egress.llm-refill-tokens-per-second=20.0",
        "analysis.retry.enabled=false",
        "analysis.mq.stage1-topic=interview-summary-it-stage1-topic",
        "analysis.mq.stage2-topic=interview-summary-it-stage2-topic",
        "analysis.mq.stage1-consumer-group=interview-summary-it-stage1-group",
        "analysis.mq.stage2-consumer-group=interview-summary-it-stage2-group",
        "analysis.mq.stage2-consume-thread-min=4",
        "analysis.mq.stage2-consume-thread-max=8",
        "analysis.mq.compensate-interval-ms=600000",
        "analysis.recovery.lease-enabled=true",
        "analysis.recovery.reaper-interval-ms=600000",
        "rocketmq.name-server=127.0.0.1:9876",
        "rocketmq.producer.group=interview-summary-it-producer",
        "rocketmq.producer.send-message-timeout=5000"
})
class SummaryLocalInfraIntegrationTest {

    @Autowired
    private SummaryService summaryService;
    @Autowired
    private AnalysisPipelineService analysisPipelineService;
    @Autowired
    private ExportService exportService;
    @Autowired
    private InterviewCleanupService cleanupService;
    @Autowired
    private InterviewRecordMapper interviewRecordMapper;
    @Autowired
    private TranscriptSegmentMapper transcriptSegmentMapper;
    @Autowired
    private AnalysisJobMapper analysisJobMapper;
    @Autowired
    private InterviewQaMapper interviewQaMapper;
    @Autowired
    private InterviewSummaryMapper interviewSummaryMapper;

    @MockitoBean
    private LlmClient llmClient;
    @MockitoBean
    private AudioStorageService audioStorageService;

    private final List<Long> createdInterviewIds = new CopyOnWriteArrayList<>();

    static boolean isLocalInfraReachable() {
        return isPortOpen("127.0.0.1", 6379)
                && isPortOpen("127.0.0.1", 9876)
                && (isPortOpen("127.0.0.1", 3307) || isPortOpen("127.0.0.1", 3306));
    }

    private static boolean isPortOpen(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    @AfterEach
    void cleanUpTestRows() {
        for (Long interviewId : createdInterviewIds) {
            interviewSummaryMapper.delete(new LambdaQueryWrapper<InterviewSummary>()
                    .eq(InterviewSummary::getInterviewId, interviewId));
            interviewQaMapper.delete(new LambdaQueryWrapper<InterviewQa>()
                    .eq(InterviewQa::getInterviewId, interviewId));
            transcriptSegmentMapper.delete(new LambdaQueryWrapper<TranscriptSegment>()
                    .eq(TranscriptSegment::getInterviewId, interviewId));
            analysisJobMapper.delete(new LambdaQueryWrapper<AnalysisJob>()
                    .eq(AnalysisJob::getInterviewId, interviewId));
            interviewRecordMapper.deleteById(interviewId);
        }
        createdInterviewIds.clear();
    }

    @Test
    void parallelQaAndSummaryExecutionOnRealRocketMqAndMySqlWithEditExportAndCleanup() throws Exception {
        Long interviewId = seedReadyInterview();

        when(llmClient.extractQaList(any(), any(), any())).thenReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "说说线程池参数", "核心线程数与队列", 1, 2)),
                300, 100, "stop"));
        when(llmClient.extractQaList(any())).thenReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "说说线程池参数", "核心线程数与队列", 1, 2)),
                300, 100, "stop"));
        when(llmClient.generateSummary(any(), any(), any())).thenReturn(new SummaryGenerateResult(
                "集成测试总结：覆盖线程池与系统设计。",
                List.of(
                        new SummaryGenerateResult.RawChapter("自我介绍与基础", "介绍项目与并发基础", 1, 2),
                        new SummaryGenerateResult.RawChapter("反问与收尾", "确认实习到岗安排", 3, 4)),
                List.of(new SummaryGenerateResult.RawTopicGroup("Java并发", List.of("线程池", "锁机制"))),
                List.of(new SummaryGenerateResult.RawExplicitItem("下周确认入职日期", 4, 4)),
                List.of(new SummaryGenerateResult.RawReviewClue("复习拒绝策略", "追问拒绝策略时停顿", 2, 2)),
                "v1", 500, 200, "stop"));

        // Trigger QA extraction and Smart Summary generation concurrently on real RocketMQ stage2-topic
        analysisPipelineService.extractQa(interviewId, false);
        GenerateSummaryResponse genResp = summaryService.generateSummary(
                interviewId, new GenerateSummaryRequest(false, false, null));
        assertThat(genResp.jobId()).isNotNull();

        // Wait for both to finish via real RocketMQ consumers
        waitUntil(Duration.ofSeconds(20), () -> {
            InterviewRecord rec = interviewRecordMapper.selectById(interviewId);
            SmartSummaryView sum = summaryService.getSummary(interviewId);
            return rec.getAnalysisStatus() == AnalysisStatus.COMPLETED
                    && sum.status() == SummaryStatus.READY;
        });

        SmartSummaryView ready = summaryService.getSummary(interviewId);
        assertThat(ready.hasContent()).isTrue();
        assertThat(ready.summaryVersion()).isEqualTo(1);
        assertThat(ready.summaryStale()).isFalse();
        assertThat(ready.content().chapters()).hasSize(2);

        // Concurrent optimistic-lock PATCH: exactly 1 succeeds, 1 fails with 40901
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        Callable<Boolean> editTask = () -> {
            gate.await(5, TimeUnit.SECONDS);
            try {
                summaryService.updateSummary(
                        interviewId,
                        new UpdateSummaryRequest(1, "并发修改总结-" + Thread.currentThread().getName(), null, List.of("clue-1")));
                return true;
            } catch (BusinessException ex) {
                return false;
            }
        };
        Future<Boolean> f1 = pool.submit(editTask);
        Future<Boolean> f2 = pool.submit(editTask);
        gate.countDown();
        int successCount = (f1.get(5, TimeUnit.SECONDS) ? 1 : 0) + (f2.get(5, TimeUnit.SECONDS) ? 1 : 0);
        pool.shutdownNow();
        assertThat(successCount).isEqualTo(1);

        // Export Markdown includes Smart Summary and omits deleted clue-1
        String md = exportService.exportMarkdown(interviewId).content();
        assertThat(md).contains("## 智能摘要");
        assertThat(md).contains("下周确认入职日期");
        assertThat(md).doesNotContain("复习拒绝策略");

        // Physical cleanup deletes interview_summary row
        InterviewRecord deleted = cleanupService.markDeletedAndCancelJobs(interviewId);
        assertThat(cleanupService.cleanupDeletedInterview(deleted)).isTrue();
        assertThat(interviewSummaryMapper.selectOne(
                new LambdaQueryWrapper<InterviewSummary>().eq(InterviewSummary::getInterviewId, interviewId))).isNull();
    }

    @Test
    void concurrentSummaryGenerateCallsDeduplicateToSingleJobAndFailureIsIsolatedFromMainStatus() throws Exception {
        Long interviewId = seedReadyInterview();

        when(llmClient.generateSummary(any(), any(), any()))
                .thenThrow(new IllegalStateException("模拟模型输出结构非法"));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<GenerateSummaryResponse>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return summaryService.generateSummary(
                        interviewId, new GenerateSummaryRequest(false, false, null));
            }));
        }
        gate.countDown();

        Set<Long> jobIds = ConcurrentHashMap.newKeySet();
        for (Future<GenerateSummaryResponse> f : futures) {
            GenerateSummaryResponse resp = f.get(10, TimeUnit.SECONDS);
            assertThat(resp.jobId()).isNotNull();
            jobIds.add(resp.jobId());
        }
        pool.shutdownNow();

        // Row lock guarantees all 4 concurrent callers share the exact same single jobId
        assertThat(jobIds).hasSize(1);

        // Wait for consumer to process and mark summary FAILED
        waitUntil(Duration.ofSeconds(15), () -> summaryService.getSummary(interviewId).status() == SummaryStatus.FAILED);

        // Main interview_record.analysis_status MUST remain READY_FOR_EXTRACT (fault isolated)
        assertThat(interviewRecordMapper.selectById(interviewId).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        SmartSummaryView failedView = summaryService.getSummary(interviewId);
        assertThat(failedView.activeJobId()).isNull();
        assertThat(failedView.lastErrorMessage()).contains("模拟模型输出结构非法");
    }

    private Long seedReadyInterview() {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(1L);
        record.setCompany("SummaryIT公司");
        record.setPosition("后端研发");
        record.setRoundName("一面");
        record.setInterviewType(InterviewType.TECH_JOB);
        record.setInterviewTime(LocalDateTime.now());
        record.setResultStatus(ResultStatus.PENDING);
        record.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        record.setTranscriptVersion(1);
        record.setQaManuallyModified(false);
        record.setQaCount(0);
        record.setDeleted(false);
        interviewRecordMapper.insert(record);
        createdInterviewIds.add(record.getId());

        for (int i = 1; i <= 4; i++) {
            TranscriptSegment seg = new TranscriptSegment();
            seg.setInterviewId(record.getId());
            seg.setSeqId(i);
            seg.setStartMs((i - 1) * 10000L);
            seg.setEndMs(i * 10000L);
            seg.setRawSpeakerId(i % 2 == 1 ? "0" : "1");
            seg.setSpeakerId(i % 2 == 1 ? "0" : "1");
            seg.setRawText("第 " + i + " 句逐字稿内容");
            seg.setEditedText("第 " + i + " 句逐字稿内容");
            seg.setEditSource(EditSource.AI);
            seg.setStatus(SegmentStatus.ACTIVE);
            transcriptSegmentMapper.insert(seg);
        }
        return record.getId();
    }

    private static void waitUntil(Duration timeout, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(condition.call())) {
                return;
            }
            Thread.sleep(200);
        }
        assertThat(condition.call()).as("Condition did not become true within " + timeout).isTrue();
    }
}
