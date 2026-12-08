package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.llm.TranscriptPatch;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.ResourceAccessException;

/**
 * End-to-end M4 fault injection & recovery integration test on real local MySQL 8 + real RocketMQ 5.3.1,
 * with all external billable APIs (OSS/FFmpeg/ASR/LLM) mocked.
 */
@SpringBootTest
@EnabledIf("isLocalInfraReachable")
@TestPropertySource(properties = {
        "spring.sql.init.mode=never",
        "analysis.dispatcher.mode=rocketmq",
        "analysis.dedup.enabled=false",
        "analysis.rate-limit.enabled=false",
        "analysis.retry.enabled=false",
        "analysis.mq.stage1-topic=interview-m4-it-stage1-topic",
        "analysis.mq.stage2-topic=interview-m4-it-stage2-topic",
        "analysis.mq.stage1-consumer-group=interview-m4-it-stage1-group",
        "analysis.mq.stage2-consumer-group=interview-m4-it-stage2-group",
        "analysis.mq.stage1-consume-thread-min=2",
        "analysis.mq.stage1-consume-thread-max=4",
        "analysis.mq.compensate-interval-ms=600000",
        "analysis.mq.compensate-delay-seconds=1",
        "analysis.recovery.lease-enabled=true",
        "analysis.recovery.lease-duration-seconds=5",
        "analysis.recovery.heartbeat-interval-ms=1000",
        "analysis.recovery.reaper-interval-ms=2000",
        "analysis.recovery.max-recovery-attempts=3",
        "rocketmq.name-server=127.0.0.1:9876",
        "rocketmq.producer.group=interview-m4-it-producer",
        "rocketmq.producer.send-message-timeout=5000"
})
class M4CheckpointRecoveryLocalInfraIntegrationTest {

    private static final long TEST_USER_ID = 998_804L;

    @Autowired
    private InterviewRecordMapper interviewRecordMapper;

    @Autowired
    private AnalysisJobMapper analysisJobMapper;

    @Autowired
    private TranscriptSegmentMapper transcriptSegmentMapper;

    @Autowired
    private InterviewQaMapper interviewQaMapper;

    @Autowired
    private PipelineStore pipelineStore;

    @Autowired
    private AnalysisDispatcher analysisDispatcher;

    @Autowired
    private StageOneExecutor stageOneExecutor;

    @Autowired
    private AnalysisJobLeaseReaper leaseReaper;

    @Autowired
    private AnalysisJobMqCompensator mqCompensator;

    @Autowired
    private AnalysisRecoveryRunner recoveryRunner;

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
    private final Set<String> mockOssObjects = ConcurrentHashMap.newKeySet();

    static boolean isLocalInfraReachable() {
        return isTcpReachable("127.0.0.1", 3307) && isTcpReachable("127.0.0.1", 9876);
    }

    private static boolean isTcpReachable(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        stageOneExecutor.setAsrPollingConfig(0L, 5);
        mockOssObjects.clear();
        doAnswer(inv -> {
            String key = inv.getArgument(0);
            mockOssObjects.add(key);
            return null;
        }).when(audioStorageService).upload(anyString(), any(InputStream.class), anyLong(), anyString());
        doAnswer(inv -> {
            String key = inv.getArgument(0);
            mockOssObjects.remove(key);
            return null;
        }).when(audioStorageService).deleteIfExists(anyString());
        when(audioStorageService.doesObjectExist(anyString()))
                .thenAnswer(inv -> mockOssObjects.contains(inv.getArgument(0, String.class)));
        when(audioStorageService.downloadToTempFile(anyString(), anyString()))
                .thenAnswer(inv -> Files.createTempFile("m4-it-dl-", ".mp3"));
        when(audioStorageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenAnswer(inv -> new PresignedUrlResult(
                        "https://mock-oss/" + inv.getArgument(0, String.class),
                        OffsetDateTime.now().plusHours(1)));
    }

    @AfterEach
    void tearDown() {
        for (Long interviewId : createdInterviewIds) {
            interviewQaMapper.delete(new LambdaQueryWrapper<InterviewQa>()
                    .eq(InterviewQa::getInterviewId, interviewId));
            transcriptSegmentMapper.delete(new LambdaQueryWrapper<TranscriptSegment>()
                    .eq(TranscriptSegment::getInterviewId, interviewId));
            analysisJobMapper.delete(new LambdaQueryWrapper<AnalysisJob>()
                    .eq(AnalysisJob::getInterviewId, interviewId));
            interviewRecordMapper.deleteById(interviewId);
        }
        for (Long jobId : createdJobIds) {
            analysisJobMapper.deleteById(jobId);
        }
        createdInterviewIds.clear();
        createdJobIds.clear();
    }

    @Test
    void fault1And2And3CheckpointReuseAndOldQaPreservationOnRealMysqlAndRocketMq() throws Exception {
        AtomicInteger ffmpegCalls = new AtomicInteger(0);
        AtomicInteger asrSubmitCalls = new AtomicInteger(0);
        AtomicInteger llmProofreadCalls = new AtomicInteger(0);

        when(audioPreprocessor.normalizeToMono16kMp3(any())).thenAnswer(inv -> {
            ffmpegCalls.incrementAndGet();
            Path norm = Files.createTempFile("m4-it-norm-", ".mp3");
            Files.writeString(norm, "normalized-audio");
            return new AudioProcessResult(norm, 60_000L, 16000, true);
        });
        AtomicBoolean failFirstAsr = new AtomicBoolean(true);
        when(asrClient.submitTask(anyString())).thenAnswer(inv -> {
            int attempt = asrSubmitCalls.incrementAndGet();
            if (failFirstAsr.compareAndSet(true, false)) {
                throw new ResourceAccessException("Injected ASR 503 on attempt 1");
            }
            return "m4-asr-task-" + attempt;
        });
        when(asrClient.queryTask(anyString())).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 3000L, "介绍一下 MySQL MVCC")),
                null));

        AtomicBoolean failFirstProofread = new AtomicBoolean(true);
        when(llmClient.proofreadTranscript(any())).thenAnswer(inv -> {
            llmProofreadCalls.incrementAndGet();
            if (failFirstProofread.compareAndSet(true, false)) {
                throw new ResourceAccessException("Injected DeepSeek 503 on proofread attempt 1");
            }
            return new ProofreadResult(
                    List.of(new TranscriptPatch(1, "0", "请介绍一下 MySQL MVCC 原理")), 80, 30);
        });

        // Dispatch Stage 1 via real RocketMQ
        InterviewRecord record = insertInterview(AnalysisStatus.PENDING, "interviews/m4/raw-1.mp3");
        Long jobId = analysisDispatcher.dispatchTranscribeAndProofread(record.getId());
        createdJobIds.add(jobId);

        // Wait for MQ retries (Fault 1: ASR 503 -> CP1 skips FFmpeg; Fault 2: LLM 503 -> CP2 skips FFmpeg & ASR)
        AnalysisJob finalJob = awaitJobTerminal(jobId, Duration.ofSeconds(45));
        assertThat(finalJob.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(interviewRecordMapper.selectById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);

        // FFmpeg MUST execute strictly once; ASR submit 2 times (1 failed + 1 succeeded, NOT re-run after LLM 503);
        // LLM proofread 2 times (1 failed + 1 succeeded).
        assertThat(ffmpegCalls.get()).isEqualTo(1);
        assertThat(asrSubmitCalls.get()).isEqualTo(2);
        assertThat(llmProofreadCalls.get()).isEqualTo(2);

        // Fault 3: Stage 2 re-extract failure preserves existing QAs & user notes
        InterviewQa existingQa = new InterviewQa();
        existingQa.setInterviewId(record.getId());
        existingQa.setSortOrder(1);
        existingQa.setCategory(QaCategory.FUNDAMENTALS);
        existingQa.setQuestion("旧问题：MVCC 原理");
        existingQa.setAnswerSummary("ReadView + UndoLog");
        existingQa.setStartSeqId(1);
        existingQa.setEndSeqId(1);
        existingQa.setStartMs(0L);
        existingQa.setEndMs(3000L);
        existingQa.setUserNotes("我的重要人工笔记");
        existingQa.setIsStarred(true);
        existingQa.setMasteryStatus(MasteryStatus.ORGANIZED);
        existingQa.setSource(QaSource.AI);
        interviewQaMapper.insert(existingQa);

        when(llmClient.extractQaList(any())).thenThrow(new IllegalStateException("Injected non-retryable QA parse error"));
        Long qaJobId = analysisDispatcher.dispatchExtractQa(record.getId(), true);
        createdJobIds.add(qaJobId);

        AnalysisJob finalQaJob = awaitJobTerminal(qaJobId, Duration.ofSeconds(15));
        assertThat(finalQaJob.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(interviewRecordMapper.selectById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);

        List<InterviewQa> remainingQas = interviewQaMapper.selectList(
                new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, record.getId()));
        assertThat(remainingQas).hasSize(1);
        assertThat(remainingQas.getFirst().getUserNotes()).isEqualTo("我的重要人工笔记");
    }

    @Test
    void healthyLongRunningJobIsProtectedByHeartbeatAndZombieJobIsReclaimedAndSplitBrainFenced() throws Exception {
        // Part A: Healthy 7s job (> 5s lease) is renewed by 1s heartbeat and never reclaimed by 2s reaper.
        AtomicInteger healthyFfmpegCalls = new AtomicInteger(0);
        when(audioPreprocessor.normalizeToMono16kMp3(any())).thenAnswer(inv -> {
            healthyFfmpegCalls.incrementAndGet();
            Thread.sleep(7_000L);
            Path norm = Files.createTempFile("m4-healthy-norm-", ".mp3");
            Files.writeString(norm, "healthy-audio");
            return new AudioProcessResult(norm, 60_000L, 16000, true);
        });
        when(asrClient.submitTask(anyString())).thenReturn("m4-healthy-asr");
        when(asrClient.queryTask("m4-healthy-asr")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "长任务心跳保活成功")),
                null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 20, 10));

        InterviewRecord healthyRec = insertInterview(AnalysisStatus.PENDING, "interviews/m4/healthy.mp3");
        Long healthyJobId = analysisDispatcher.dispatchTranscribeAndProofread(healthyRec.getId());
        createdJobIds.add(healthyJobId);

        AnalysisJob doneHealthyJob = awaitJobTerminal(healthyJobId, Duration.ofSeconds(45));
        assertThat(doneHealthyJob.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(doneHealthyJob.getRecoveryCount()).isZero();
        assertThat(healthyFfmpegCalls.get()).isEqualTo(1);

        // Part B: Zombie RUNNING job (simulated crashed consumer A after transcode, lease expired)
        // is reclaimed by LeaseReaper and finished by consumer B via Checkpoint 1 (0 FFmpeg calls).
        AtomicInteger zombieFfmpegCalls = new AtomicInteger(0);
        when(audioPreprocessor.normalizeToMono16kMp3(any())).thenAnswer(inv -> {
            zombieFfmpegCalls.incrementAndGet();
            Path norm = Files.createTempFile("m4-zombie-norm-", ".mp3");
            Files.writeString(norm, "should-not-run");
            return new AudioProcessResult(norm, 60_000L, 16000, true);
        });
        when(asrClient.submitTask(anyString())).thenReturn("m4-zombie-asr");
        when(asrClient.queryTask("m4-zombie-asr")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 2000L, "接管后转写成功")),
                null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 30, 15));

        String existingNormalizedKey = "interviews/m4/normalized/already-done.mp3";
        mockOssObjects.add(existingNormalizedKey);
        InterviewRecord zombieRec = insertInterview(AnalysisStatus.TRANSCRIBING, "interviews/m4/zombie.mp3");
        zombieRec.setNormalizedAudioKey(existingNormalizedKey);
        zombieRec.setAudioDurationMs(60_000L);
        interviewRecordMapper.updateById(zombieRec);

        AnalysisJob zombieJob = new AnalysisJob();
        zombieJob.setInterviewId(zombieRec.getId());
        zombieJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        zombieJob.setStatus(JobStatus.RUNNING);
        zombieJob.setCurrentStage(JobStage.TRANSCRIBING);
        zombieJob.setExecutionVersion(1);
        zombieJob.setRecoveryCount(0);
        zombieJob.setLeaseExpireAt(LocalDateTime.now().minusSeconds(10));
        zombieJob.setMqSendStatus(MqSendStatus.SENT);
        zombieJob.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        analysisJobMapper.insert(zombieJob);
        createdJobIds.add(zombieJob.getId());

        // Wait for scheduled LeaseReaper + RocketMQ consumer B to take over and finish
        AnalysisJob healedJob = awaitJobTerminal(zombieJob.getId(), Duration.ofSeconds(20));
        assertThat(healedJob.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(healedJob.getRecoveryCount()).isEqualTo(1);
        assertThat(healedJob.getExecutionVersion()).isGreaterThanOrEqualTo(3);
        assertThat(zombieFfmpegCalls.get()).isZero();
        assertThat(interviewRecordMapper.selectById(zombieRec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);

        // Simulate stale consumer A waking up with old execution_version=1 trying to renew or overwrite
        assertThat(pipelineStore.renewJobLease(zombieJob.getId(), 1, LocalDateTime.now().plusMinutes(5))).isFalse();
        assertThat(pipelineStore.applyProofreadPatchesIfNotDeleted(
                zombieRec.getId(), zombieJob.getId(), 1,
                List.of(new TranscriptPatch(1, "0", "旧消费者脏写")), 1, 1, LocalDateTime.now())).isFalse();
        List<TranscriptSegment> segs = pipelineStore.listTranscriptSegments(zombieRec.getId());
        assertThat(segs).hasSize(1);
        assertThat(segs.getFirst().getEditedText()).isEqualTo("接管后转写成功");
    }

    @Test
    void concurrentReaperCompetitionRecoveryExhaustionAndStartupProtectionOnRealMysql() throws Exception {
        // 1. Concurrent LeaseReaper CAS race: 4 threads reap the same expired job -> strictly 1 succeeds!
        // Use a future virtual cutoff so background @Scheduled reaper does not race with the 4-thread harness.
        LocalDateTime virtualNow = LocalDateTime.now().plusSeconds(20);
        InterviewRecord raceRec = insertInterview(AnalysisStatus.TRANSCODING, "interviews/m4/race.mp3");
        AnalysisJob raceJob = new AnalysisJob();
        raceJob.setInterviewId(raceRec.getId());
        raceJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        raceJob.setStatus(JobStatus.RUNNING);
        raceJob.setCurrentStage(JobStage.TRANSCODING);
        raceJob.setExecutionVersion(1);
        raceJob.setRecoveryCount(0);
        raceJob.setLeaseExpireAt(virtualNow.minusSeconds(10));
        raceJob.setMqSendStatus(MqSendStatus.SENT);
        raceJob.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        analysisJobMapper.insert(raceJob);
        createdJobIds.add(raceJob.getId());

        // Use direct store CAS race across 4 threads to verify DB-level exclusivity cleanly
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Callable<Boolean> task = () -> {
                startGate.await(5, TimeUnit.SECONDS);
                return pipelineStore.reclaimExpiredRunningJob(raceJob.getId(), 1, virtualNow, virtualNow);
            };
            futures.add(pool.submit(task));
        }
        startGate.countDown();
        int wins = 0;
        for (Future<Boolean> f : futures) {
            if (Boolean.TRUE.equals(f.get(5, TimeUnit.SECONDS))) {
                wins++;
            }
        }
        pool.shutdownNow();
        assertThat(wins).isEqualTo(1);

        // Verify Compensator respects COALESCE(mq_last_send_at, created_at) delay before picking up reclaimed job
        assertThat(mqCompensator.compensatePendingJobs(virtualNow)).isZero(); // within 1s delay
        AnalysisJob reclaimed = analysisJobMapper.selectById(raceJob.getId());
        assertThat(reclaimed.getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(reclaimed.getMqSendStatus()).isEqualTo(MqSendStatus.PENDING);
        assertThat(reclaimed.getRecoveryCount()).isEqualTo(1);

        // 2. Recovery attempts exhausted (recovery_count == 3 -> 4th timeout marks FAILED)
        InterviewRecord exhaustedRec = insertInterview(AnalysisStatus.PROOFREADING, "interviews/m4/exhausted.mp3");
        AnalysisJob exhaustedJob = new AnalysisJob();
        exhaustedJob.setInterviewId(exhaustedRec.getId());
        exhaustedJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        exhaustedJob.setStatus(JobStatus.RUNNING);
        exhaustedJob.setCurrentStage(JobStage.PROOFREADING);
        exhaustedJob.setExecutionVersion(5);
        exhaustedJob.setRecoveryCount(3);
        exhaustedJob.setLeaseExpireAt(virtualNow.minusSeconds(10));
        exhaustedJob.setMqSendStatus(MqSendStatus.SENT);
        exhaustedJob.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        analysisJobMapper.insert(exhaustedJob);
        createdJobIds.add(exhaustedJob.getId());

        leaseReaper.reapExpiredJobs(virtualNow);
        AnalysisJob afterExhausted = analysisJobMapper.selectById(exhaustedJob.getId());
        assertThat(afterExhausted.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(interviewRecordMapper.selectById(exhaustedRec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.PROOFREAD_FAILED);

        // 3. Startup recovery in rocketmq mode protects QUEUED & healthy RUNNING jobs
        InterviewRecord queuedRec = insertInterview(AnalysisStatus.TRANSCODING, "interviews/m4/queued.mp3");
        AnalysisJob queuedJob = new AnalysisJob();
        queuedJob.setInterviewId(queuedRec.getId());
        queuedJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        queuedJob.setStatus(JobStatus.QUEUED);
        queuedJob.setCurrentStage(JobStage.TRANSCODING);
        queuedJob.setExecutionVersion(0);
        queuedJob.setRecoveryCount(0);
        queuedJob.setMqSendStatus(MqSendStatus.SENT);
        queuedJob.setCreatedAt(LocalDateTime.now());
        analysisJobMapper.insert(queuedJob);
        createdJobIds.add(queuedJob.getId());

        InterviewRecord activeRunningRec = insertInterview(AnalysisStatus.TRANSCRIBING, "interviews/m4/active.mp3");
        AnalysisJob activeRunningJob = new AnalysisJob();
        activeRunningJob.setInterviewId(activeRunningRec.getId());
        activeRunningJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        activeRunningJob.setStatus(JobStatus.RUNNING);
        activeRunningJob.setCurrentStage(JobStage.TRANSCRIBING);
        activeRunningJob.setExecutionVersion(1);
        activeRunningJob.setRecoveryCount(0);
        activeRunningJob.setLeaseExpireAt(LocalDateTime.now().plusMinutes(5));
        activeRunningJob.setMqSendStatus(MqSendStatus.SENT);
        activeRunningJob.setCreatedAt(LocalDateTime.now());
        analysisJobMapper.insert(activeRunningJob);
        createdJobIds.add(activeRunningJob.getId());

        recoveryRunner.recoverIncompleteJobs();

        assertThat(analysisJobMapper.selectById(queuedJob.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(analysisJobMapper.selectById(activeRunningJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
    }

    private InterviewRecord insertInterview(AnalysisStatus status, String originalKey) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(TEST_USER_ID);
        record.setCompany("M4InfraTestCo");
        record.setPosition("Java Backend");
        record.setRoundName("一面");
        record.setInterviewTime(LocalDateTime.now());
        record.setResultStatus(ResultStatus.PENDING);
        record.setOriginalAudioKey(originalKey);
        record.setAnalysisStatus(status);
        record.setTranscriptVersion(0);
        record.setQaManuallyModified(false);
        record.setQaCount(0);
        record.setDeleted(false);
        interviewRecordMapper.insert(record);
        createdInterviewIds.add(record.getId());
        return record;
    }

    private AnalysisJob awaitJobTerminal(Long jobId, Duration timeout) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        AnalysisJob latest = null;
        while (System.currentTimeMillis() < deadline) {
            latest = analysisJobMapper.selectById(jobId);
            if (latest != null && PipelineStateMachine.isTerminal(latest.getStatus())) {
                return latest;
            }
            Thread.sleep(200L);
        }
        throw new AssertionError("Timed out waiting for jobId=" + jobId
                + " to reach terminal state; last=" + (latest != null ? latest.getStatus() : "null"));
    }
}
