package com.interviewreplay.pipeline;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.GlobalExceptionHandler;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.config.WebConfig;
import com.interviewreplay.controller.AnalysisJobController;
import com.interviewreplay.entity.dto.AnalysisStatusView;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.JobSummary;
import com.interviewreplay.entity.dto.StageChanged;
import com.interviewreplay.service.AnalysisPipelineService;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = AnalysisJobControllerTest.Config.class)
@AutoConfigureMockMvc
class AnalysisJobControllerTest {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({GlobalExceptionHandler.class, WebConfig.class, AnalysisJobController.class})
    static class Config {
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private AnalysisPipelineService analysisPipelineService;

    @Test
    void returnsAnalysisStatusContract() throws Exception {
        JobSummary latestJob = new JobSummary(
                10L,
                JobType.EXTRACT_QA,
                JobStatus.SUCCEEDED,
                JobStage.EXTRACTING,
                null,
                LocalDateTime.of(2026, 12, 2, 19, 0, 0),
                LocalDateTime.of(2026, 12, 2, 19, 1, 0));
        when(analysisPipelineService.getAnalysisStatus(1L)).thenReturn(new AnalysisStatusView(
                1L, AnalysisStatus.COMPLETED, null, 5, 3, 2, true, latestJob));

        mvc.perform(get("/api/v1/interviews/1/analysis-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.interviewId").value(1))
                .andExpect(jsonPath("$.data.analysisStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.transcriptVersion").value(3))
                .andExpect(jsonPath("$.data.qaSourceVersion").value(2))
                .andExpect(jsonPath("$.data.transcriptStale").value(true))
                .andExpect(jsonPath("$.data.latestJob.id").value(10))
                .andExpect(jsonPath("$.data.latestJob.status").value("SUCCEEDED"));
    }

    @Test
    void retryReturns202Accepted() throws Exception {
        when(analysisPipelineService.retry(1L))
                .thenReturn(new JobAccepted(21L, AnalysisStatus.PROOFREADING));

        mvc.perform(post("/api/v1/interviews/1/jobs/retry"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.jobId").value(21))
                .andExpect(jsonPath("$.data.analysisStatus").value("PROOFREADING"));
    }

    @Test
    void skipProofreadReturns200Or409WhenInvalidState() throws Exception {
        when(analysisPipelineService.skipProofread(1L))
                .thenReturn(new StageChanged(AnalysisStatus.READY_FOR_EXTRACT));
        when(analysisPipelineService.skipProofread(2L))
                .thenThrow(new BusinessException(ErrorCode.INVALID_STATE));

        mvc.perform(post("/api/v1/interviews/1/jobs/skip-proofread"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.analysisStatus").value("READY_FOR_EXTRACT"));

        mvc.perform(post("/api/v1/interviews/2/jobs/skip-proofread"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
    }

    @Test
    void extractQaHandles202And40902And40001() throws Exception {
        when(analysisPipelineService.extractQa(1L, false))
                .thenThrow(new BusinessException(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED));
        when(analysisPipelineService.extractQa(1L, true))
                .thenReturn(new JobAccepted(33L, AnalysisStatus.EXTRACTING));

        mvc.perform(post("/api/v1/interviews/1/jobs/extract-qa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mvc.perform(post("/api/v1/interviews/1/jobs/extract-qa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmedOverwrite\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40902));

        mvc.perform(post("/api/v1/interviews/1/jobs/extract-qa")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmedOverwrite\":true}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.jobId").value(33))
                .andExpect(jsonPath("$.data.analysisStatus").value("EXTRACTING"));
    }
}
