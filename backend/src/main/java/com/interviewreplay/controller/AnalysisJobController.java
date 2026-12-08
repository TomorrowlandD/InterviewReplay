package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.AnalysisStatusView;
import com.interviewreplay.entity.dto.ExtractQaRequest;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.StageChanged;
import com.interviewreplay.resilience.IngressRateLimit;
import com.interviewreplay.service.AnalysisPipelineService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/interviews/{id}")
public class AnalysisJobController {

    private final AnalysisPipelineService analysisPipelineService;

    public AnalysisJobController(AnalysisPipelineService analysisPipelineService) {
        this.analysisPipelineService = analysisPipelineService;
    }

    @GetMapping("/analysis-status")
    public Result<AnalysisStatusView> getAnalysisStatus(@PathVariable Long id) {
        return Result.ok(analysisPipelineService.getAnalysisStatus(id));
    }

    @IngressRateLimit
    @PostMapping("/jobs/retry")
    public ResponseEntity<Result<JobAccepted>> retry(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(Result.ok(analysisPipelineService.retry(id)));
    }

    @PostMapping("/jobs/skip-proofread")
    public Result<StageChanged> skipProofread(@PathVariable Long id) {
        return Result.ok(analysisPipelineService.skipProofread(id));
    }

    @IngressRateLimit
    @PostMapping("/jobs/extract-qa")
    public ResponseEntity<Result<JobAccepted>> extractQa(
            @PathVariable Long id,
            @RequestBody @Valid ExtractQaRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(Result.ok(analysisPipelineService.extractQa(id, request.confirmedOverwrite())));
    }
}
