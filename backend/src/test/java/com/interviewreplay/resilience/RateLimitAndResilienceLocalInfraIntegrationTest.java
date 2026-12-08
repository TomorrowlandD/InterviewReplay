package com.interviewreplay.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.ExternalApiException;
import com.interviewreplay.integration.llm.DeepSeekLlmClient;
import com.interviewreplay.integration.llm.ExtractedQa;
import com.interviewreplay.integration.llm.QaExtractResult;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import com.interviewreplay.service.AnalysisPipelineService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * End-to-end local infrastructure integration test for M3 rate limiting and fault tolerance
 * using real MySQL 8, real Redis 7, and real RocketMQ 5.3.1, with only the underlying
 * {@link DeepSeekLlmClient} HTTP delegate mocked (zero billable API calls).
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIf("isLocalInfraReachable")
@TestPropertySource(properties = {
        "spring.sql.init.mode=never",
        "analysis.dispatcher.mode=rocketmq",
        "analysis.dedup.enabled=false",
        "analysis.rate-limit.enabled=true",
        "analysis.rate-limit.key-prefix=rl-m3-it",
        "analysis.rate-limit.ingress.capacity=3",
        "analysis.rate-limit.ingress.refill-tokens-per-second=0.1",
        "analysis.rate-limit.egress.llm-capacity=3",
        "analysis.rate-limit.egress.llm-refill-tokens-per-second=0.25",
        "analysis.rate-limit.egress.max-wait-ms=300",
        "analysis.rate-limit.egress.poll-interval-ms=100",
        "analysis.retry.enabled=true",
        "analysis.retry.max-retries=2",
        "analysis.retry.base-delay-ms=100",
        "analysis.retry.max-delay-ms=400",
        "analysis.mq.stage1-topic=interview-analysis-stage1-m3-it-topic",
        "analysis.mq.stage2-topic=interview-analysis-stage2-m3-it-topic",
        "analysis.mq.stage1-consumer-group=interview-stage1-m3-it-group",
        "analysis.mq.stage2-consumer-group=interview-stage2-m3-it-group",
        "analysis.mq.stage2-consume-thread-min=2",
        "analysis.mq.stage2-consume-thread-max=4",
        "analysis.mq.max-reconsume-times=3",
        "rocketmq.name-server=127.0.0.1:9876",
        "rocketmq.producer.group=interview-m3-it-producer",
        "rocketmq.producer.send-message-timeout=5000"
})
class RateLimitAndResilienceLocalInfraIntegrationTest {

    private static final long TEST_USER_ID = 998_803L;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private RedissonClient redissonClient;
    @Autowired
    private InterviewRecordMapper interviewRecordMapper;
    @Autowired
    private TranscriptSegmentMapper transcriptSegmentMapper;
    @Autowired
    private AnalysisJobMapper analysisJobMapper;
    @Autowired
    private InterviewQaMapper interviewQaMapper;
    @Autowired
    private AnalysisPipelineService analysisPipelineService;

    @MockitoBean
    private DeepSeekLlmClient deepSeekLlmClient;

    private final List<Long> createdInterviewIds = new ArrayList<>();

    static boolean isLocalInfraReachable() {
        return isPortReachable("127.0.0.1", 6379)
                && isPortReachable("127.0.0.1", 9876)
                && (isPortReachable("127.0.0.1", 3307) || isPortReachable("127.0.0.1", 3306));
    }

    private static boolean isPortReachable(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    @BeforeEach
    void setUp() {
        reset(deepSeekLlmClient);
        clearRateLimitKeys();
    }

    @AfterEach
    void tearDown() {
        clearRateLimitKeys();
        for (Long interviewId : createdInterviewIds) {
            interviewQaMapper.delete(new LambdaQueryWrapper<com.interviewreplay.entity.InterviewQa>()
                    .eq(com.interviewreplay.entity.InterviewQa::getInterviewId, interviewId));
            transcriptSegmentMapper.delete(new LambdaQueryWrapper<TranscriptSegment>()
                    .eq(TranscriptSegment::getInterviewId, interviewId));
            analysisJobMapper.delete(new LambdaQueryWrapper<AnalysisJob>()
                    .eq(AnalysisJob::getInterviewId, interviewId));
            interviewRecordMapper.deleteById(interviewId);
        }
        createdInterviewIds.clear();
    }

    private void clearRateLimitKeys() {
        redissonClient.getKeys().deleteByPattern("rl-m3-it:*");
    }

    @Test
    void enforcesIngressRateLimitWithRealRedisAndReturns429() throws Exception {
        Long interviewId = createReadyInterview("ingress-rl");
        when(deepSeekLlmClient.extractQaList(anyList())).thenReturn(sampleQaResult());

        int nonLimitedCount = 0;
        int rateLimitedCount = 0;
        for (int i = 0; i < 5; i++) {
            MvcResult res = mvc.perform(post("/api/v1/interviews/{id}/jobs/extract-qa", interviewId)
                            .header("X-User-Id", "88001")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"confirmedOverwrite\":true}"))
                    .andReturn();
            int statusCode = res.getResponse().getStatus();
            if (statusCode == 429) {
                rateLimitedCount++;
                assertThat(res.getResponse().getContentAsString()).contains("42901");
            } else {
                nonLimitedCount++;
            }
        }

        assertThat(nonLimitedCount).isEqualTo(3);
        assertThat(rateLimitedCount).isEqualTo(2);

        // Wait for the accepted job to settle before teardown
        waitForTerminalStatus(interviewId, 20_000L);
    }

    @Test
    void recoversTransient503WithinSingleMqDeliveryViaAppLevelBackoff() throws Exception {
        Long interviewId = createReadyInterview("transient-503");

        AtomicInteger calls = new AtomicInteger();
        when(deepSeekLlmClient.extractQaList(anyList())).thenAnswer(inv -> {
            int attempt = calls.incrementAndGet();
            if (attempt <= 2) {
                throw new ExternalApiException("deepseek", "extractQaList", 503, true, "DeepSeek HTTP 503", null);
            }
            return sampleQaResult();
        });

        analysisPipelineService.extractQa(interviewId, true);
        InterviewRecord settled = waitForTerminalStatus(interviewId, 35_000L);

        assertThat(settled.getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void fastFailsOnNonRetryable401WithStrictlyOneLlmCall() throws Exception {
        Long interviewId = createReadyInterview("fast-fail-401");
        AtomicInteger calls = new AtomicInteger();
        when(deepSeekLlmClient.extractQaList(anyList())).thenAnswer(inv -> {
            calls.incrementAndGet();
            throw new ExternalApiException("deepseek", "extractQaList", 401, false, "DeepSeek HTTP 401", null);
        });

        analysisPipelineService.extractQa(interviewId, true);
        InterviewRecord settled = waitForTerminalStatus(interviewId, 15_000L);

        assertThat(settled.getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACT_FAILED);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void egressRateLimitCollaboratesWithRocketMqDelayedRetryWithoutBusinessFailure() throws Exception {
        List<Long> ids = List.of(
                createReadyInterview("egress-mq-1"),
                createReadyInterview("egress-mq-2"),
                createReadyInterview("egress-mq-3"),
                createReadyInterview("egress-mq-4"));
        AtomicInteger calls = new AtomicInteger();
        when(deepSeekLlmClient.extractQaList(anyList())).thenAnswer(inv -> {
            calls.incrementAndGet();
            return sampleQaResult();
        });

        // Bucket capacity=3, refill=0.25/s, maxWait=300ms:
        // First 3 jobs consume all tokens immediately; 4th job hits EgressRateLimitedException,
        // rolls back RUNNING -> QUEUED, and succeeds on RocketMQ delayed redelivery (~10s).
        for (Long id : ids) {
            analysisPipelineService.extractQa(id, true);
        }

        for (Long id : ids) {
            InterviewRecord settled = waitForTerminalStatus(id, 30_000L);
            assertThat(settled.getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        }
        assertThat(calls.get()).isEqualTo(4);
    }

    private Long createReadyInterview(String tag) {
        LocalDateTime now = LocalDateTime.now();
        InterviewRecord record = new InterviewRecord();
        record.setUserId(TEST_USER_ID);
        record.setCompany("M3-IT-" + tag);
        record.setPosition("Backend");
        record.setRoundName("R1");
        record.setInterviewTime(now);
        record.setResultStatus(ResultStatus.PENDING);
        record.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        record.setTranscriptVersion(1);
        record.setQaCount(0);
        record.setQaManuallyModified(false);
        record.setDeleted(false);
        record.setCreatedAt(now);
        record.setUpdatedAt(now);
        interviewRecordMapper.insert(record);
        createdInterviewIds.add(record.getId());

        TranscriptSegment seg = new TranscriptSegment();
        seg.setInterviewId(record.getId());
        seg.setSeqId(1);
        seg.setStartMs(0L);
        seg.setEndMs(3000L);
        seg.setRawSpeakerId("0");
        seg.setSpeakerId("0");
        seg.setRawText("请介绍一下 Redis 令牌桶限流原理");
        seg.setEditedText("请介绍一下 Redis 令牌桶限流原理");
        seg.setEditSource(EditSource.RAW);
        seg.setStatus(SegmentStatus.ACTIVE);
        seg.setCreatedAt(now);
        seg.setUpdatedAt(now);
        transcriptSegmentMapper.insert(seg);

        return record.getId();
    }

    private InterviewRecord waitForTerminalStatus(Long interviewId, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        InterviewRecord latest = null;
        while (System.currentTimeMillis() < deadline) {
            latest = interviewRecordMapper.selectById(interviewId);
            if (latest != null && (latest.getAnalysisStatus() == AnalysisStatus.COMPLETED
                    || latest.getAnalysisStatus() == AnalysisStatus.EXTRACT_FAILED)) {
                return latest;
            }
            Thread.sleep(250L);
        }
        return latest;
    }

    private static QaExtractResult sampleQaResult() {
        return new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "Redis 令牌桶原理", "通过 Lua 脚本原子补充与扣减令牌", 1, 1)),
                120,
                45,
                "stop");
    }
}
