package com.interviewreplay.service;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.GlobalExceptionHandler;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.common.ResultStatus;
import com.interviewreplay.config.WebConfig;
import com.interviewreplay.controller.AudioController;
import com.interviewreplay.controller.ExportController;
import com.interviewreplay.controller.InterviewController;
import com.interviewreplay.controller.QaController;
import com.interviewreplay.controller.TranscriptController;
import com.interviewreplay.entity.dto.InterviewCreated;
import com.interviewreplay.entity.dto.InterviewDeleted;
import com.interviewreplay.entity.dto.InterviewDetail;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.MultipartInitResponse;
import com.interviewreplay.entity.dto.PageResult;
import com.interviewreplay.entity.dto.QaDeleted;
import com.interviewreplay.entity.dto.QaItem;
import com.interviewreplay.entity.dto.QaList;
import com.interviewreplay.entity.dto.SegmentView;
import com.interviewreplay.entity.dto.SignPartsResponse;
import com.interviewreplay.entity.dto.SignedPartUrl;
import com.interviewreplay.entity.dto.TranscriptSaved;
import com.interviewreplay.entity.dto.TranscriptView;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.integration.storage.UploadedPartInfo;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = T3ControllersSliceTest.Config.class)
@AutoConfigureMockMvc
class T3ControllersSliceTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({
            GlobalExceptionHandler.class,
            WebConfig.class,
            InterviewController.class,
            AudioController.class,
            TranscriptController.class,
            QaController.class,
            ExportController.class
    })
    static class Config {
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private InterviewService interviewService;
    @MockitoBean
    private AudioService audioService;
    @MockitoBean
    private MultipartAudioUploadService multipartAudioUploadService;
    @MockitoBean
    private TranscriptService transcriptService;
    @MockitoBean
    private QaService qaService;
    @MockitoBean
    private ExportService exportService;

    @Test
    void interviewEndpointsFollowContractAndErrorCodes() throws Exception {
        when(interviewService.createInterview(any())).thenReturn(new InterviewCreated(42L));
        mvc.perform(post("/api/v1/interviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "company": "字节跳动",
                                  "position": "后端开发",
                                  "roundName": "一面",
                                  "interviewTime": "2026-12-02T19:00:00"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(42));

        mvc.perform(post("/api/v1/interviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mvc.perform(post("/api/v1/interviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "company": "清华大学",
                                  "position": "计算机学硕",
                                  "roundName": "预推免",
                                  "interviewTime": "2026-09-15T09:30:00",
                                  "interviewType": "GRAD_RECOMMENDATION",
                                  "expectedSpeakerCount": 1
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mvc.perform(post("/api/v1/interviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "company": "清华大学",
                                  "position": "计算机学硕",
                                  "roundName": "预推免",
                                  "interviewTime": "2026-09-15T09:30:00",
                                  "interviewType": "GRAD_RECOMMENDATION",
                                  "expectedSpeakerCount": 21
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        when(interviewService.listInterviews(any())).thenReturn(new PageResult<>(List.of(), 0, 1, 20));
        mvc.perform(get("/api/v1/interviews")
                        .param("keyword", "字节")
                        .param("interviewType", "GRAD_RECOMMENDATION"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(20));

        InterviewDetail detail = new InterviewDetail(
                42L, "字节跳动", "后端开发", "一面", InterviewType.TECH_JOB, null, LocalDateTime.of(2026, 12, 2, 19, 0),
                ResultStatus.PENDING, AnalysisStatus.READY_FOR_EXTRACT, null,
                true, 120_000L, 1024L, Map.of("0", "面试官"), 2, 1, true, false, 0,
                "总结", LocalDateTime.of(2026, 12, 2, 19, 0), LocalDateTime.of(2026, 12, 2, 19, 5));
        when(interviewService.getInterviewDetail(42L)).thenReturn(detail);
        mvc.perform(get("/api/v1/interviews/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.interviewType").value("TECH_JOB"))
                .andExpect(jsonPath("$.data.transcriptStale").value(true))
                .andExpect(jsonPath("$.data.hasAudio").value(true));

        when(interviewService.getInterviewDetail(999L)).thenThrow(new BusinessException(ErrorCode.NOT_FOUND));
        mvc.perform(get("/api/v1/interviews/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));

        when(interviewService.deleteInterview(42L)).thenReturn(new InterviewDeleted(true));
        mvc.perform(delete("/api/v1/interviews/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));
    }

    @Test
    void audioEndpointsUseFilePartAndReturnAcceptedAndPresignedUrl() throws Exception {
        when(audioService.uploadAudio(eq(42L), any()))
                .thenReturn(new JobAccepted(88L, AnalysisStatus.TRANSCODING));

        MockMultipartFile audioFile = new MockMultipartFile(
                "file", "recording.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        mvc.perform(multipart("/api/v1/interviews/42/audio").file(audioFile))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.jobId").value(88))
                .andExpect(jsonPath("$.data.analysisStatus").value("TRANSCODING"));

        MockMultipartFile wrongPart = new MockMultipartFile(
                "audio", "recording.mp3", "audio/mpeg", new byte[] {1, 2, 3});
        mvc.perform(multipart("/api/v1/interviews/42/audio").file(wrongPart))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        when(audioService.getAudioUrl(42L)).thenReturn(
                new PresignedUrlResult("https://oss.example/signed.mp3", OffsetDateTime.parse("2026-12-02T19:30:00+08:00")));
        mvc.perform(get("/api/v1/interviews/42/audio-url"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.url").value("https://oss.example/signed.mp3"))
                .andExpect(jsonPath("$.data.expiresAt").value("2026-12-02T19:30:00+08:00"));

        when(multipartAudioUploadService.init(eq(42L), any())).thenReturn(new MultipartInitResponse(
                "up-1", "interviews/42/original/a.mp3", 5242880, 2, true,
                OffsetDateTime.parse("2026-12-06T17:00:00Z"),
                List.of(new UploadedPartInfo(1, 5242880L, "etag-1"))));
        mvc.perform(post("/api/v1/interviews/42/audio/multipart/init")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fileName": "a.mp3",
                                  "fileSize": 6000000,
                                  "fileMd5": "d41d8cd98f00b204e9800998ecf8427e",
                                  "contentType": "audio/mpeg"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uploadId").value("up-1"))
                .andExpect(jsonPath("$.data.resumed").value(true));

        when(multipartAudioUploadService.signParts(eq(42L), eq("up-1"), any())).thenReturn(new SignPartsResponse(
                OffsetDateTime.parse("2026-12-05T17:15:00Z"),
                List.of(new SignedPartUrl(2, "https://oss.example/part2"))));
        mvc.perform(post("/api/v1/interviews/42/audio/multipart/up-1/sign-parts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partNumbers\": [2]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.urls[0].partNumber").value(2));

        when(multipartAudioUploadService.complete(42L, "up-1"))
                .thenReturn(new JobAccepted(108L, AnalysisStatus.TRANSCODING));
        mvc.perform(post("/api/v1/interviews/42/audio/multipart/up-1/complete"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.jobId").value(108))
                .andExpect(jsonPath("$.data.analysisStatus").value("TRANSCODING"));
    }

    @Test
    void transcriptEndpointsReturnViewAndSavedResult() throws Exception {
        when(transcriptService.getTranscript(42L)).thenReturn(new TranscriptView(
                Map.of("0", "面试官"), 1, null, false,
                List.of(new SegmentView(
                        1, 0L, 1200L, "0", "0", "请做一下自我介绍", "请做一下自我介绍",
                        EditSource.RAW, SegmentStatus.ACTIVE, null))));
        mvc.perform(get("/api/v1/interviews/42/transcript"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.segments[0].seqId").value(1));

        when(transcriptService.saveTranscript(eq(42L), any()))
                .thenReturn(new TranscriptSaved(2, 1, true, 1));
        mvc.perform(put("/api/v1/interviews/42/transcript")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "speakerMapping": {"0": "面试官", "1": "候选人"},
                                  "updates": [{"seqId": 1, "editedText": "请先做个自我介绍"}]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transcriptVersion").value(2))
                .andExpect(jsonPath("$.data.transcriptStale").value(true))
                .andExpect(jsonPath("$.data.updatedCount").value(1));
    }

    @Test
    void qaEndpointsBindChineseCategoryAndReturnCreated() throws Exception {
        QaItem item = new QaItem(
                10L, 1, QaCategory.PROJECT, "介绍一下你的核心项目", "高并发订单系统",
                1, 5, 0L, 30_000L, "笔记", null, true, MasteryStatus.ORGANIZED, QaSource.MANUAL,
                LocalDateTime.of(2026, 12, 2, 20, 0));
        when(qaService.listQas(eq(42L), any())).thenReturn(new QaList(List.of(item), 1, true));
        mvc.perform(get("/api/v1/interviews/42/qas")
                        .param("category", "项目深挖")
                        .param("starredOnly", "true")
                        .param("masteryStatus", "ORGANIZED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].category").value("项目深挖"))
                .andExpect(jsonPath("$.data.qaManuallyModified").value(true));

        when(qaService.createQa(eq(42L), any())).thenReturn(item);
        mvc.perform(post("/api/v1/interviews/42/qas")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "category": "项目深挖",
                                  "question": "介绍一下你的核心项目"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.source").value("MANUAL"));

        when(qaService.updateQa(eq(42L), eq(10L), any())).thenReturn(item);
        mvc.perform(patch("/api/v1/interviews/42/qas/10")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isStarred\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isStarred").value(true));

        when(qaService.deleteQa(42L, 10L)).thenReturn(new QaDeleted(true, 0));
        mvc.perform(delete("/api/v1/interviews/42/qas/10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.qaCount").value(0));
    }

    @Test
    void exportEndpointReturnsMarkdownAttachmentHeaders() throws Exception {
        when(exportService.exportMarkdown(42L))
                .thenReturn(new ExportService.MarkdownExport("字节跳动-后端开发-一面-面试复盘.md", "# 复盘\n"));

        mvc.perform(get("/api/v1/interviews/42/export/markdown"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/markdown;charset=utf-8"))
                .andExpect(header().string("Content-Disposition", containsString("attachment;")))
                .andExpect(content().string("# 复盘\n"));
    }
}
