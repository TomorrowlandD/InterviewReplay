package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * End-to-end local infrastructure integration test using real MySQL 8, real Redis 7,
 * and real RocketMQ 5.3.1, with all billable external APIs (OSS/FFmpeg/ASR/LLM) mocked.
 */
@SpringBootTest
@EnabledIf("isLocalInfraReachable")
@TestPropertySource(properties = {
        "spring.sql.init.mode=never",
        "analysis.dispatcher.mode=rocketmq",
        "analysis.dedup.enabled=true",
        "analysis.dedup.lock-wait-seconds=2",
        "analysis.dedup.lock-watchdog-timeout-ms=10000",
        "analysis.mq.stage1-consume-thread-min=4",
        "analysis.mq.stage1-consume-thread-max=6",
        "analysis.mq.stage1-max-reconsume-times=6",
        "analysis.mq.stage1-consumer-group=interview-stage1-dedup-it-group",
        "analysis.mq.stage2-consumer-group=interview-stage2-dedup-it-group",
        "rocketmq.name-server=127.0.0.1:9876",
        "rocketmq.producer.group=interview-dedup-it-producer",
        "rocketmq.producer.send-message-timeout=5000"
})
class StageOneDedupLocalInfraIntegrationTest {

    private static final long TEST_USER_ID = 998_801L;

    @Autowired
    private InterviewRecordMapper interviewRecordMapper;

    @Autowired
    private AnalysisJobMapper analysisJobMapper;

    @Autowired
    private TranscriptSegmentMapper transcriptSegmentMapper;

    @Autowired
    private PipelineStore pipelineStore;

    @Autowired
    private AnalysisDispatcher analysisDispatcher;

    @Autowired
    private StageOneExecutor stageOneExecutor;

    @Autowired
    private RocketMQTemplate rocketMQTemplate;

    @Value("${analysis.mq.stage1-topic}")
    private String stage1Topic;

    @MockitoBean
    private AudioStorageService audioStorageService;

    @MockitoBean
    private AudioPreprocessor audioPreprocessor;

    @MockitoBean
    private AsrClient asrClient;

    @MockitoBean
    private LlmClient llmClient;

    private final List<Long> createdInterviewIds = new CopyOnWriteArrayList<>();
    private final List<Long> createdJobIds = new CopyOnWriteArrayList<>();

    private final AtomicInteger ffmpegCalls = new AtomicInteger();
    private final AtomicInteger asrCalls = new AtomicInteger();
    private final AtomicInteger llmCalls = new AtomicInteger();
    private final AtomicInteger copyCalls = new AtomicInteger();
    private final AtomicLong mockAsrDelayMs = new AtomicLong(0L);

    static boolean isLocalInfraReachable() {
        int mysqlPort = resolveMysqlPort();
        return isPortOpen("127.0.0.1", mysqlPort)
                && isPortOpen("127.0.0.1", 6379)
                && isPortOpen("127.0.0.1", 9876);
    }

    private static int resolveMysqlPort() {
        String envPort = System.getenv("MYSQL_PORT");
        if (envPort != null && !envPort.isBlank()) {
            return Integer.parseInt(envPort.trim());
        }
        Path dotenv = Path.of("../.env");
        if (!Files.exists(dotenv)) {
            dotenv = Path.of(".env");
        }
        if (Files.exists(dotenv)) {
            try {
                for (String line : Files.readAllLines(dotenv)) {
                    String s = line.trim();
                    if (s.startsWith("MYSQL_PORT=")) {
                        return Integer.parseInt(s.substring("MYSQL_PORT=".length()).trim());
                    }
                }
            } catch (IOException ignored) {
                // fallback
            }
        }
        return 3306;
    }

    private static boolean isPortOpen(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        ffmpegCalls.set(0);
        asrCalls.set(0);
        llmCalls.set(0);
        copyCalls.set(0);
        mockAsrDelayMs.set(0L);
        stageOneExecutor.setAsrPollingConfig(0L, 5);

        when(audioStorageService.downloadToTempFile(anyString(), anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            if (key != null && key.contains("broken")) {
                throw new IllegalArgumentException("simulated corrupted audio file");
            }
            Path p = Files.createTempFile("it-dl-", ".mp3");
            Files.writeString(p, "mock-raw");
            return p;
        });
        doAnswer(inv -> {
            copyCalls.incrementAndGet();
            return null;
        }).when(audioStorageService).copyObject(anyString(), anyString());
        when(audioStorageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock-oss/audio.mp3", OffsetDateTime.now().plusHours(1)));

        when(audioPreprocessor.normalizeToMono16kMp3(any())).thenAnswer(inv -> {
            ffmpegCalls.incrementAndGet();
            Path p = Files.createTempFile("it-norm-", ".mp3");
            Files.writeString(p, "mock-norm");
            return new AudioProcessResult(p, 45_000L, 16000, true);
        });

        when(asrClient.submitTask(anyString())).thenAnswer(inv -> {
            asrCalls.incrementAndGet();
            long delay = mockAsrDelayMs.get();
            if (delay > 0) {
                Thread.sleep(delay);
            }
            return "mock-asr-" + UUID.randomUUID();
        });
        when(asrClient.queryTask(anyString())).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(
                        new AsrSegment(1, "0", 0L, 1500L, "请做一下自我介绍"),
                        new AsrSegment(2, "1", 1500L, 4000L, "你好，我有三年后端开发经验")),
                null));

        when(llmClient.proofreadTranscript(any())).thenAnswer(inv -> {
            llmCalls.incrementAndGet();
            return new ProofreadResult(List.of(), 100, 30);
        });
    }

    @AfterEach
    void cleanUpTestRows() {
        for (Long interviewId : createdInterviewIds) {
            transcriptSegmentMapper.delete(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<TranscriptSegment>()
                            .eq(TranscriptSegment::getInterviewId, interviewId));
            analysisJobMapper.delete(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AnalysisJob>()
                            .eq(AnalysisJob::getInterviewId, interviewId));
            interviewRecordMapper.deleteById(interviewId);
        }
        createdInterviewIds.clear();
        createdJobIds.clear();
    }

    @Test
    void fiveConcurrentIdenticalUploadsTriggerRealLockContentionMqRetryAndReuse() throws Exception {
        // Make mock ASR exceed lock-wait-seconds (2s) so 4 concurrent workers genuinely hit lock busy -> MQ delay retry
        mockAsrDelayMs.set(4_500L);
        String md5 = UUID.randomUUID().toString().replace("-", "");
        long fileSize = 10_485_760L;

        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            InterviewRecord rec = createInterview(
                    md5, fileSize, "interviews/it/original/" + md5 + "-" + i + ".mp3", AnalysisStatus.PENDING);
            interviewIds.add(rec.getId());
        }

        // Dispatch all 5 simultaneously via real RocketMqAnalysisDispatcher -> real RocketMQ StageOne topic
        for (Long interviewId : interviewIds) {
            jobIds.add(analysisDispatcher.dispatchTranscribeAndProofread(interviewId));
        }

        // Wait up to 45s (4.5s initial parse + 10s RocketMQ level-1 delay retry)
        waitUntilAllJobsTerminal(jobIds, 45_000L);

        assertThat(ffmpegCalls.get()).isEqualTo(1);
        assertThat(asrCalls.get()).isEqualTo(1);
        assertThat(llmCalls.get()).isEqualTo(1);
        assertThat(copyCalls.get()).isEqualTo(4);

        Set<String> normalizedKeys = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            AnalysisJob finishedJob = pipelineStore.findJobById(jobIds.get(i));
            InterviewRecord finishedRec = pipelineStore.findInterviewById(interviewIds.get(i));
            assertThat(finishedJob.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(finishedRec.getAnalysisStatus()).isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
            assertThat(finishedRec.getNormalizedAudioKey()).isNotBlank();
            normalizedKeys.add(finishedRec.getNormalizedAudioKey());
            assertThat(pipelineStore.listTranscriptSegments(interviewIds.get(i))).hasSize(2);
        }
        // Every interview must own an independent OSS normalized key
        assertThat(normalizedKeys).hasSize(5);
    }

    @Test
    void duplicateJobIdMessageIsBlockedByMySqlCasIdempotency() throws Exception {
        String md5 = UUID.randomUUID().toString().replace("-", "");
        InterviewRecord rec = createInterview(
                md5, 2048L, "interviews/it/original/" + md5 + ".mp3", AnalysisStatus.TRANSCODING);
        AnalysisJob job = createJob(rec.getId());

        AnalysisJobMessage msg = new AnalysisJobMessage(
                job.getId(), rec.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);
        rocketMQTemplate.syncSend(stage1Topic, msg);
        rocketMQTemplate.syncSend(stage1Topic, msg);

        waitUntilAllJobsTerminal(List.of(job.getId()), 15_000L);
        Thread.sleep(500L);

        assertThat(pipelineStore.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(ffmpegCalls.get()).isEqualTo(1);
        assertThat(asrCalls.get()).isEqualTo(1);
        assertThat(llmCalls.get()).isEqualTo(1);
    }

    @Test
    void firstHolderNonRetryableFailureAllowsRetryingWaiterToSucceed() throws Exception {
        String md5 = UUID.randomUUID().toString().replace("-", "");
        long fileSize = 3072L;

        // First interview triggers a non-retryable download error while holding lock -> fails & releases lock
        InterviewRecord broken = createInterview(
                md5, fileSize, "interviews/it/original/" + md5 + "-broken.mp3", AnalysisStatus.PENDING);
        InterviewRecord healthy = createInterview(
                md5, fileSize, "interviews/it/original/" + md5 + "-ok.mp3", AnalysisStatus.PENDING);

        Long brokenJobId = analysisDispatcher.dispatchTranscribeAndProofread(broken.getId());
        Long healthyJobId = analysisDispatcher.dispatchTranscribeAndProofread(healthy.getId());

        waitUntilAllJobsTerminal(List.of(brokenJobId, healthyJobId), 30_000L);

        assertThat(pipelineStore.findJobById(brokenJobId).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(pipelineStore.findInterviewById(broken.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);

        assertThat(pipelineStore.findJobById(healthyJobId).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(pipelineStore.findInterviewById(healthy.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(ffmpegCalls.get()).isEqualTo(1);
    }

    private InterviewRecord createInterview(
            String md5, long fileSize, String originalAudioKey, AnalysisStatus initialStatus) {
        InterviewRecord rec = new InterviewRecord();
        rec.setUserId(TEST_USER_ID);
        rec.setCompany("DedupIT");
        rec.setPosition("Backend");
        rec.setRoundName("一面");
        rec.setInterviewTime(LocalDateTime.now());
        rec.setResultStatus(ResultStatus.PENDING);
        rec.setOriginalAudioKey(originalAudioKey);
        rec.setAudioMd5(md5);
        rec.setAudioFileSize(fileSize);
        rec.setAnalysisStatus(initialStatus);
        rec.setTranscriptVersion(0);
        rec.setQaManuallyModified(false);
        rec.setQaCount(0);
        rec.setDeleted(false);
        interviewRecordMapper.insert(rec);
        createdInterviewIds.add(rec.getId());
        return rec;
    }

    private AnalysisJob createJob(Long interviewId) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(JobStatus.QUEUED);
        job.setCurrentStage(JobStage.TRANSCODING);
        job.setMqSendStatus(MqSendStatus.PENDING);
        job.setMqSendRetryCount(0);
        job.setCreatedAt(LocalDateTime.now());
        analysisJobMapper.insert(job);
        createdJobIds.add(job.getId());
        return job;
    }

    private void waitUntilAllJobsTerminal(List<Long> jobIds, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            boolean allDone = true;
            for (Long id : jobIds) {
                AnalysisJob job = pipelineStore.findJobById(id);
                if (job == null || job.getStatus() == JobStatus.QUEUED || job.getStatus() == JobStatus.RUNNING) {
                    allDone = false;
                    break;
                }
            }
            if (allDone) {
                return;
            }
            Thread.sleep(300L);
        }
        throw new AssertionError("Timed out waiting for jobs " + jobIds + " to reach terminal status");
    }
}
