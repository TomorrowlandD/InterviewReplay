package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.mapper.AnalysisJobMapper;
import com.interviewreplay.mapper.InterviewQaMapper;
import com.interviewreplay.mapper.InterviewRecordMapper;
import com.interviewreplay.mapper.InterviewSummaryMapper;
import com.interviewreplay.mapper.TranscriptSegmentMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SummaryPipelineStoreTest {

    private InterviewRecordMapper interviewRecordMapper;
    private AnalysisJobMapper analysisJobMapper;
    private InterviewSummaryMapper interviewSummaryMapper;
    private MyBatisPipelineStore store;

    @BeforeAll
    static void initLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, AnalysisJob.class);
        TableInfoHelper.initTableInfo(assistant, InterviewRecord.class);
        TableInfoHelper.initTableInfo(assistant, InterviewSummary.class);
    }

    @BeforeEach
    void setUp() {
        interviewRecordMapper = mock(InterviewRecordMapper.class);
        analysisJobMapper = mock(AnalysisJobMapper.class);
        interviewSummaryMapper = mock(InterviewSummaryMapper.class);
        store = new MyBatisPipelineStore(
                interviewRecordMapper,
                analysisJobMapper,
                mock(TranscriptSegmentMapper.class),
                mock(InterviewQaMapper.class),
                interviewSummaryMapper);
    }

    @Test
    void findLatestJobExcludesGenerateSummaryJobsInQueryFilter() {
        AnalysisJob qaJob = new AnalysisJob();
        qaJob.setId(50L);
        qaJob.setInterviewId(1L);
        qaJob.setJobType(JobType.EXTRACT_QA);
        when(analysisJobMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(qaJob);

        AnalysisJob latest = store.findLatestJob(1L);
        assertThat(latest).isSameAs(qaJob);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<AnalysisJob>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(analysisJobMapper).selectOne(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("job_type IN");
    }

    @Test
    void inMemoryStoreIsolatesMainPipelineLatestJobFromGenerateSummary() {
        InMemoryPipelineStore mem = new InMemoryPipelineStore();
        InterviewRecord record = new InterviewRecord();
        record.setAnalysisStatus(AnalysisStatus.EXTRACTING);
        record.setTranscriptVersion(2);
        mem.saveInterview(record);

        AnalysisJob qaJob = new AnalysisJob();
        qaJob.setInterviewId(record.getId());
        qaJob.setJobType(JobType.EXTRACT_QA);
        qaJob.setStatus(JobStatus.RUNNING);
        qaJob.setCurrentStage(JobStage.EXTRACTING);
        mem.insertJob(qaJob);

        AnalysisJob summaryJob = new AnalysisJob();
        summaryJob.setInterviewId(record.getId());
        summaryJob.setJobType(JobType.GENERATE_SUMMARY);
        summaryJob.setStatus(JobStatus.QUEUED);
        summaryJob.setCurrentStage(JobStage.SUMMARIZING);
        mem.insertJob(summaryJob);

        assertThat(mem.findLatestJob(record.getId()).getId()).isEqualTo(qaJob.getId());
        assertThat(mem.markInterviewFailedIfLatestJob(
                record.getId(), qaJob.getId(), AnalysisStatus.EXTRACT_FAILED, "extract failed")).isTrue();
        assertThat(mem.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);
    }

    @Test
    void lockOrInitSummaryInsertsIgnoreAndLocksRow() {
        InterviewSummary expected = new InterviewSummary();
        expected.setId(99L);
        expected.setInterviewId(7L);
        expected.setStatus(SummaryStatus.NOT_GENERATED);
        when(interviewSummaryMapper.lockRowByInterviewId(7L)).thenReturn(99L);
        when(interviewSummaryMapper.selectById(99L)).thenReturn(expected);

        InterviewSummary locked = store.lockOrInitSummary(7L);

        assertThat(locked).isSameAs(expected);
        verify(interviewSummaryMapper).insertIgnoreDefault(7L);
        verify(interviewSummaryMapper).lockRowByInterviewId(7L);
        verify(interviewSummaryMapper).selectById(99L);
    }

    @Test
    void atomicallyReplaceSummaryRequiresActiveInterviewAndJobOwnershipAndVersion() {
        InterviewRecord active = new InterviewRecord();
        active.setId(1L);
        active.setDeleted(false);
        when(interviewRecordMapper.selectById(1L)).thenReturn(active);
        when(analysisJobMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        when(interviewSummaryMapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1, 0);

        SummaryContent content = new SummaryContent(
                "overview",
                List.of(new SummaryContent.Chapter("ch-1", "Intro", "Summary", 1, 5, 0L, 5000L)),
                List.of(),
                new SummaryContent.FollowUps(List.of(), List.of()));

        boolean first = store.atomicallyReplaceSummaryIfNotDeleted(
                1L, 10L, 1, 0, 2, "v1", content, 500, 200, LocalDateTime.now());
        boolean secondVersionMismatch = store.atomicallyReplaceSummaryIfNotDeleted(
                1L, 10L, 1, 0, 2, "v1", content, 500, 200, LocalDateTime.now());

        assertThat(first).isTrue();
        assertThat(secondVersionMismatch).isFalse();
    }

    @Test
    void atomicallyReplaceSummaryAbortsWhenInterviewDeleted() {
        InterviewRecord deleted = new InterviewRecord();
        deleted.setId(1L);
        deleted.setDeleted(true);
        when(interviewRecordMapper.selectById(1L)).thenReturn(deleted);

        boolean result = store.atomicallyReplaceSummaryIfNotDeleted(
                1L, 10L, 1, 0, 2, "v1", null, 100, 50, LocalDateTime.now());

        assertThat(result).isFalse();
        verify(interviewSummaryMapper, never()).update(any(), any());
    }

    @Test
    void inMemorySummaryStoreEnforcesVersionAndGeneratingGuards() {
        InMemoryPipelineStore mem = new InMemoryPipelineStore();
        InterviewRecord record = new InterviewRecord();
        record.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        record.setTranscriptVersion(2);
        mem.saveInterview(record);

        InterviewSummary initialized = mem.lockOrInitSummary(record.getId());
        assertThat(initialized.getStatus()).isEqualTo(SummaryStatus.NOT_GENERATED);
        assertThat(initialized.getSummaryVersion()).isEqualTo(0);

        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(record.getId());
        job.setJobType(JobType.GENERATE_SUMMARY);
        job.setStatus(JobStatus.RUNNING);
        job.setExecutionVersion(1);
        mem.insertJob(job);

        assertThat(mem.beginSummaryGeneration(record.getId(), job.getId())).isTrue();

        SummaryContent content = new SummaryContent(
                "v1 overview",
                List.of(new SummaryContent.Chapter("ch-1", "Stage 1", "Intro", 1, 10, 0L, 10000L)),
                List.of(),
                new SummaryContent.FollowUps(List.of(), List.of()));

        // Edit while GENERATING must fail
        assertThat(mem.updateSummaryManualEdit(record.getId(), 0, content)).isFalse();

        // Atomic replace succeeds and bumps version 0 -> 1
        assertThat(mem.atomicallyReplaceSummaryIfNotDeleted(
                record.getId(), job.getId(), 1, 0, 2, "v1", content, 300, 120, LocalDateTime.now())).isTrue();
        InterviewSummary ready = mem.findSummaryByInterviewId(record.getId());
        assertThat(ready.getStatus()).isEqualTo(SummaryStatus.READY);
        assertThat(ready.getSummaryVersion()).isEqualTo(1);
        assertThat(ready.getActiveJobId()).isNull();

        // Edit with wrong expected version fails; right version succeeds and bumps 1 -> 2
        assertThat(mem.updateSummaryManualEdit(record.getId(), 0, content)).isFalse();
        assertThat(mem.updateSummaryManualEdit(record.getId(), 1, content)).isTrue();
        assertThat(mem.findSummaryByInterviewId(record.getId()).getSummaryVersion()).isEqualTo(2);
        assertThat(mem.findSummaryByInterviewId(record.getId()).getManuallyModified()).isTrue();
    }
}
