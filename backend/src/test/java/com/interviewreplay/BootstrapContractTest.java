package com.interviewreplay;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.GlobalExceptionHandler;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.Result;
import com.interviewreplay.config.WebConfig;
import com.interviewreplay.entity.dto.ExtractQaRequest;
import com.interviewreplay.entity.dto.InterviewQuery;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import jakarta.validation.Valid;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = BootstrapContractTest.Config.class)
@AutoConfigureMockMvc
class BootstrapContractTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({GlobalExceptionHandler.class, WebConfig.class, ProbeController.class})
    static class Config {}

    @RestController
    static class ProbeController {
        @GetMapping("/api/probe")
        Result<QaCategory> filter(@RequestParam QaCategory category) {
            return Result.ok(category);
        }

        @PostMapping("/api/probe")
        Result<Boolean> probe(@RequestBody @Valid ExtractQaRequest request) {
            if (!request.confirmedOverwrite()) {
                throw new BusinessException(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);
            }
            return Result.ok(true);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void followsWireFormatsAndPaginationDefaults() throws Exception {
        var page = new InterviewQuery(null, null, null, null, null);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(20);
        assertThat(json.writeValueAsString(LocalDateTime.parse("2026-12-02T19:00:00")))
                .isEqualTo("\"2026-12-02T19:00:00\"");
        var signed = new PresignedUrlResult("example", OffsetDateTime.parse("2026-12-02T19:30:00+08:00"));
        assertThat(json.valueToTree(signed).get("expiresAt").asText()).isEqualTo("2026-12-02T19:30:00+08:00");
        assertThat(json.readValue("\"项目深挖\"", QaCategory.class)).isEqualTo(QaCategory.PROJECT);
    }

    @Test
    void mapsValidationAndOverwriteConfirmationToDistinctApiErrors() throws Exception {
        mvc.perform(post("/api/probe").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
        mvc.perform(post("/api/probe").contentType("application/json").content("{\"confirmedOverwrite\":false}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(40902));
        mvc.perform(post("/api/probe").contentType("application/json").content("{\"confirmedOverwrite\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("ok")).andExpect(jsonPath("$.data").value(true));
    }

    @Test
    void bindsChineseCategoryInQueryAndResponse() throws Exception {
        mvc.perform(get("/api/probe").param("category", "项目深挖"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value("项目深挖"));
        mvc.perform(get("/api/probe").param("category", "unknown"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void corsAllowsLocalFrontendPatchRequests() throws Exception {
        mvc.perform(options("/api/probe").header("Origin", "http://127.0.0.1:5173")
                        .header("Access-Control-Request-Method", "PATCH"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:5173"));
    }
}
