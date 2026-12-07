package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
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
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies real MySQL 8 InnoDB row-lock CAS semantics for MyBatisPipelineStore:
 * - Concurrent claimQueuedJob (strict QUEUED -> RUNNING) allows strictly 1 winner.
 * - releaseRunningJobToQueued (strict RUNNING -> QUEUED) rejects non-RUNNING/terminal states.
 * - MQ send status transitions, retry attempt increments, pending scan, and latest-job DLQ guard.
 */
class MyBatisPipelineStoreMySqlConcurrencyTest {

    private static HikariDataSource dataSource;
    private static InterviewRecordMapper interviewRecordMapper;
    private static AnalysisJobMapper analysisJobMapper;
    private static TranscriptSegmentMapper transcriptSegmentMapper;
    private static InterviewQaMapper interviewQaMapper;
    private static TransactionTemplate transactionTemplate;
    private static MyBatisPipelineStore store;
    private static boolean mysqlAvailable = false;

    @BeforeAll
    static void setUpDatabase() throws Exception {
        Map<String, String> env = loadDotEnv();
        String host = resolve("MYSQL_HOST", env, "127.0.0.1");
        String port = resolve("MYSQL_PORT", env, "3306");
        String database = resolve("MYSQL_DATABASE", env, "interview_replay");
        String username = resolve("MYSQL_USERNAME", env, "root");
        String password = resolve("MYSQL_PASSWORD", env, "");

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database
                + "?characterEncoding=UTF-8&connectTimeout=2000&socketTimeout=5000");
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(20);
        config.setConnectionTimeout(3000);

        try {
            dataSource = new HikariDataSource(config);
            try (Connection ignored = dataSource.getConnection()) {
                mysqlAvailable = true;
            }
        } catch (Exception ex) {
            if (dataSource != null) {
                dataSource.close();
                dataSource = null;
            }
            mysqlAvailable = false;
            return;
        }

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setTransactionFactory(new SpringManagedTransactionFactory());
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(InterviewRecordMapper.class);
        configuration.addMapper(AnalysisJobMapper.class);
        configuration.addMapper(TranscriptSegmentMapper.class);
        configuration.addMapper(InterviewQaMapper.class);
        factoryBean.setConfiguration(configuration);

        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        SqlSessionTemplate sqlSessionTemplate = new SqlSessionTemplate(sqlSessionFactory);
        interviewRecordMapper = sqlSessionTemplate.getMapper(InterviewRecordMapper.class);
        analysisJobMapper = sqlSessionTemplate.getMapper(AnalysisJobMapper.class);
        transcriptSegmentMapper = sqlSessionTemplate.getMapper(TranscriptSegmentMapper.class);
        interviewQaMapper = sqlSessionTemplate.getMapper(InterviewQaMapper.class);
        transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        store = new MyBatisPipelineStore(
                interviewRecordMapper, analysisJobMapper, transcriptSegmentMapper, interviewQaMapper);
    }

    @AfterAll
    static void tearDownDatabase() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void concurrentClaimQueuedJobAllowsStrictlyOneWinnerInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL CAS test");

        Long interviewId = insertTestInterview(AnalysisStatus.TRANSCODING);
        Long jobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, LocalDateTime.now());

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())) {
                        winners.incrementAndGet();
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }

            assertThat(winners.get()).isEqualTo(1);
            AnalysisJob claimed = store.findJobById(jobId);
            assertThat(claimed.getStatus()).isEqualTo(JobStatus.RUNNING);

            // Second claim on RUNNING must fail.
            assertThat(store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())).isFalse();

            // Release RUNNING -> QUEUED succeeds once, then rejects second release.
            assertThat(store.releaseRunningJobToQueued(jobId, "transient timeout")).isTrue();
            assertThat(store.releaseRunningJobToQueued(jobId, "duplicate release")).isFalse();
            assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.QUEUED);

            // Re-claim after release succeeds, then mark SUCCEEDED; release must reject terminal state.
            assertThat(store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())).isTrue();
            assertThat(store.markJobSucceeded(jobId, 10, 20, LocalDateTime.now())).isTrue();
            assertThat(store.releaseRunningJobToQueued(jobId, "should not rollback terminal")).isFalse();
            assertThat(store.claimQueuedJob(jobId, JobStage.TRANSCODING, LocalDateTime.now())).isFalse();
        } finally {
            pool.shutdownNow();
            cleanup(interviewId, List.of(jobId));
        }
    }

    @Test
    void mqSendStatusTransitionsAndPendingScanWorkInRealMySql() {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL MQ store test");

        Long interviewId = insertTestInterview(AnalysisStatus.TRANSCODING);
        LocalDateTime oldTime = LocalDateTime.now().minusMinutes(5);
        LocalDateTime recentTime = LocalDateTime.now().plusSeconds(30);
        Long oldPendingJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, oldTime);
        Long freshPendingJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, recentTime);
        Long failExhaustedJobId = insertTestJob(interviewId, JobStatus.QUEUED, MqSendStatus.PENDING, oldTime);

        try {
            List<AnalysisJob> overdue = store.findPendingMqJobsCreatedBefore(LocalDateTime.now().minusSeconds(15), 100);
            assertThat(overdue).extracting(AnalysisJob::getId)
                    .contains(oldPendingJobId, failExhaustedJobId)
                    .doesNotContain(freshPendingJobId);

            assertThat(store.recordJobMqSendAttempt(oldPendingJobId, LocalDateTime.now())).isTrue();
            assertThat(store.findJobById(oldPendingJobId).getMqSendRetryCount()).isEqualTo(1);

            assertThat(store.markJobMqSent(oldPendingJobId, "RMQ-MSG-123", LocalDateTime.now())).isTrue();
            AnalysisJob sentJob = store.findJobById(oldPendingJobId);
            assertThat(sentJob.getMqSendStatus()).isEqualTo(MqSendStatus.SENT);
            assertThat(sentJob.getMqMsgId()).isEqualTo("RMQ-MSG-123");
            // Idempotent guard: already SENT returns false
            assertThat(store.markJobMqSent(oldPendingJobId, "RMQ-MSG-999", LocalDateTime.now())).isFalse();

            assertThat(store.markJobMqSendFailed(failExhaustedJobId, "broker unreachable", LocalDateTime.now())).isTrue();
            AnalysisJob failedJob = store.findJobById(failExhaustedJobId);
            assertThat(failedJob.getMqSendStatus()).isEqualTo(MqSendStatus.FAILED);
            assertThat(failedJob.getStatus()).isEqualTo(JobStatus.FAILED);

            // Stale job cannot overwrite interview status; latest job (freshPendingJobId by created_at) can.
            assertThat(store.markInterviewFailedIfLatestJob(
                    interviewId, oldPendingJobId, AnalysisStatus.TRANSCRIBE_FAILED, "stale")).isFalse();
            assertThat(store.markInterviewFailedIfLatestJob(
                    interviewId, freshPendingJobId, AnalysisStatus.TRANSCRIBE_FAILED, "latest failed")).isTrue();
            assertThat(store.findInterviewById(interviewId).getAnalysisStatus())
                    .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
        } finally {
            cleanup(interviewId, List.of(oldPendingJobId, freshPendingJobId, failExhaustedJobId));
        }
    }

    @Test
    void concurrentQaFirstWriteAndOverwriteHaveZeroDeadlocksInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL QA concurrency test");

        int concurrency = 8;
        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            Long iid = insertTestInterview(AnalysisStatus.EXTRACTING);
            interviewIds.add(iid);
            jobIds.add(insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            // Phase 1: Concurrent first-time QA write (0 existing rows per interview)
            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = jobIds.get(idx);
                List<InterviewQa> firstBatch = List.of(
                        buildQa(iid, 1, "Q1-first-" + idx),
                        buildQa(iid, 2, "Q2-first-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.atomicallyReplaceQasIfNotDeleted(iid, jid, 1, firstBatch, 100, 40, LocalDateTime.now())));
                assertThat(ok).isTrue();
            });

            for (Long iid : interviewIds) {
                List<InterviewQa> saved = interviewQaMapper.selectList(
                        new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid));
                assertThat(saved).hasSize(2);
                assertThat(store.findInterviewById(iid).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
                assertThat(store.findInterviewById(iid).getQaCount()).isEqualTo(2);
            }

            // Phase 2: Concurrent overwrite (re-extraction replacing 2 old QAs with 3 new QAs)
            List<Long> secondJobIds = new ArrayList<>();
            for (Long iid : interviewIds) {
                secondJobIds.add(insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now()));
            }
            jobIds.addAll(secondJobIds);

            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = secondJobIds.get(idx);
                List<InterviewQa> secondBatch = List.of(
                        buildQa(iid, 1, "Q1-overwrite-" + idx),
                        buildQa(iid, 2, "Q2-overwrite-" + idx),
                        buildQa(iid, 3, "Q3-overwrite-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.atomicallyReplaceQasIfNotDeleted(iid, jid, 2, secondBatch, 120, 60, LocalDateTime.now())));
                assertThat(ok).isTrue();
            });

            for (int i = 0; i < concurrency; i++) {
                Long iid = interviewIds.get(i);
                List<InterviewQa> replaced = interviewQaMapper.selectList(
                        new LambdaQueryWrapper<InterviewQa>()
                                .eq(InterviewQa::getInterviewId, iid)
                                .orderByAsc(InterviewQa::getSortOrder));
                assertThat(replaced).hasSize(3);
                assertThat(replaced).extracting(InterviewQa::getQuestion)
                        .containsExactly("Q1-overwrite-" + i, "Q2-overwrite-" + i, "Q3-overwrite-" + i);
                assertThat(store.findInterviewById(iid).getQaCount()).isEqualTo(3);
                assertThat(store.findInterviewById(iid).getQaSourceVersion()).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
            cleanupAll(interviewIds, jobIds);
        }
    }

    @Test
    void concurrentTranscriptFirstWriteAndOverwriteHaveZeroDeadlocksInRealMySql() throws Exception {
        Assumptions.assumeTrue(mysqlAvailable, "Local MySQL is not reachable; skipping real MySQL transcript concurrency test");

        int concurrency = 8;
        List<Long> interviewIds = new ArrayList<>();
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < concurrency; i++) {
            Long iid = insertTestInterview(AnalysisStatus.TRANSCRIBING);
            interviewIds.add(iid);
            jobIds.add(insertTestJob(iid, JobStatus.RUNNING, MqSendStatus.SENT, LocalDateTime.now()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            // Phase 1: Concurrent first-time transcript segment write
            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = jobIds.get(idx);
                List<TranscriptSegment> firstSegments = List.of(
                        buildSegment(iid, 1, "first-seg-1-" + idx),
                        buildSegment(iid, 2, "first-seg-2-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.saveTranscriptSegmentsIfNotDeleted(iid, jid, firstSegments)));
                assertThat(ok).isTrue();
            });

            for (Long iid : interviewIds) {
                assertThat(store.listTranscriptSegments(iid)).hasSize(2);
                assertThat(store.findInterviewById(iid).getAnalysisStatus()).isEqualTo(AnalysisStatus.PROOFREADING);
            }

            // Phase 2: Concurrent overwrite of existing transcript segments
            runConcurrentTransactions(pool, concurrency, idx -> {
                Long iid = interviewIds.get(idx);
                Long jid = jobIds.get(idx);
                List<TranscriptSegment> updatedSegments = List.of(
                        buildSegment(iid, 1, "overwrite-seg-1-" + idx),
                        buildSegment(iid, 2, "overwrite-seg-2-" + idx),
                        buildSegment(iid, 3, "overwrite-seg-3-" + idx));
                boolean ok = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                        store.saveTranscriptSegmentsIfNotDeleted(iid, jid, updatedSegments)));
                assertThat(ok).isTrue();
            });

            for (int i = 0; i < concurrency; i++) {
                List<TranscriptSegment> saved = store.listTranscriptSegments(interviewIds.get(i));
                assertThat(saved).hasSize(3);
                assertThat(saved).extracting(TranscriptSegment::getEditedText)
                        .containsExactly("overwrite-seg-1-" + i, "overwrite-seg-2-" + i, "overwrite-seg-3-" + i);
            }
        } finally {
            pool.shutdownNow();
            cleanupAll(interviewIds, jobIds);
        }
    }

    private void runConcurrentTransactions(
            ExecutorService pool,
            int threads,
            java.util.function.IntConsumer task) throws Exception {
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    task.accept(idx);
                } catch (Throwable ex) {
                    errors.add(ex);
                }
            }));
        }
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        assertThat(errors).isEmpty();
    }

    private static InterviewQa buildQa(Long interviewId, int sortOrder, String question) {
        InterviewQa qa = new InterviewQa();
        qa.setInterviewId(interviewId);
        qa.setSortOrder(sortOrder);
        qa.setCategory(QaCategory.FUNDAMENTALS);
        qa.setQuestion(question);
        qa.setAnswerSummary("summary for " + question);
        qa.setStartSeqId(1);
        qa.setEndSeqId(2);
        qa.setStartMs(0L);
        qa.setEndMs(5000L);
        qa.setIsStarred(false);
        qa.setMasteryStatus(MasteryStatus.TODO);
        qa.setSource(QaSource.AI);
        return qa;
    }

    private static TranscriptSegment buildSegment(Long interviewId, int seqId, String text) {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setInterviewId(interviewId);
        seg.setSeqId(seqId);
        seg.setStartMs((seqId - 1) * 1000L);
        seg.setEndMs(seqId * 1000L);
        seg.setRawSpeakerId("0");
        seg.setSpeakerId("0");
        seg.setRawText(text);
        seg.setEditedText(text);
        seg.setEditSource(EditSource.RAW);
        seg.setStatus(SegmentStatus.ACTIVE);
        return seg;
    }

    private void cleanupAll(List<Long> interviewIds, List<Long> jobIds) {
        for (Long iid : interviewIds) {
            interviewQaMapper.delete(new LambdaQueryWrapper<InterviewQa>().eq(InterviewQa::getInterviewId, iid));
            transcriptSegmentMapper.delete(
                    new LambdaQueryWrapper<TranscriptSegment>().eq(TranscriptSegment::getInterviewId, iid));
        }
        for (Long jid : jobIds) {
            if (jid != null) {
                analysisJobMapper.deleteById(jid);
            }
        }
        for (Long iid : interviewIds) {
            if (iid != null) {
                interviewRecordMapper.deleteById(iid);
            }
        }
    }

    private Long insertTestInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(1L);
        record.setCompany("M2aCasTestCo");
        record.setPosition("Backend");
        record.setRoundName("一面");
        record.setInterviewTime(LocalDateTime.now());
        record.setResultStatus(ResultStatus.PENDING);
        record.setOriginalAudioKey("audio/test-cas.mp3");
        record.setAnalysisStatus(status);
        record.setTranscriptVersion(0);
        record.setQaManuallyModified(false);
        record.setQaCount(0);
        record.setDeleted(false);
        interviewRecordMapper.insert(record);
        return record.getId();
    }

    private Long insertTestJob(Long interviewId, JobStatus status, MqSendStatus mqSendStatus, LocalDateTime createdAt) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        job.setStatus(status);
        job.setCurrentStage(JobStage.TRANSCODING);
        job.setMqSendStatus(mqSendStatus);
        job.setMqSendRetryCount(0);
        job.setCreatedAt(createdAt);
        store.insertJob(job);
        return job.getId();
    }

    private void cleanup(Long interviewId, List<Long> jobIds) {
        for (Long jobId : jobIds) {
            if (jobId != null) {
                analysisJobMapper.deleteById(jobId);
            }
        }
        if (interviewId != null) {
            interviewRecordMapper.deleteById(interviewId);
        }
    }

    private static Map<String, String> loadDotEnv() {
        Map<String, String> map = new HashMap<>();
        List<Path> candidates = List.of(Path.of("../.env"), Path.of(".env"));
        for (Path path : candidates) {
            if (!Files.exists(path)) {
                continue;
            }
            try {
                for (String line : Files.readAllLines(path)) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int idx = trimmed.indexOf('=');
                    if (idx > 0) {
                        String key = trimmed.substring(0, idx).trim();
                        String value = trimmed.substring(idx + 1).trim();
                        map.putIfAbsent(key, value);
                    }
                }
            } catch (IOException ignored) {
                // ignore unreadable .env
            }
        }
        return map;
    }

    private static String resolve(String key, Map<String, String> dotEnv, String fallback) {
        String envVal = System.getenv(key);
        if (envVal != null && !envVal.isBlank()) {
            return envVal;
        }
        String fileVal = dotEnv.get(key);
        if (fileVal != null && !fileVal.isBlank()) {
            return fileVal;
        }
        return fallback;
    }
}
