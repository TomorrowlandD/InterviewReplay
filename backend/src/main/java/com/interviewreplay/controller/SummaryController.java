package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.GenerateSummaryRequest;
import com.interviewreplay.entity.dto.GenerateSummaryResponse;
import com.interviewreplay.entity.dto.SmartSummaryView;
import com.interviewreplay.entity.dto.UpdateSummaryRequest;
import com.interviewreplay.resilience.IngressRateLimit;
import com.interviewreplay.service.SummaryService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/interviews/{id}/summary")
public class SummaryController {

    private final SummaryService summaryService;

    public SummaryController(SummaryService summaryService) {
        this.summaryService = summaryService;
    }

    @GetMapping
    public Result<SmartSummaryView> getSummary(@PathVariable Long id) {
        return Result.ok(summaryService.getSummary(id));
    }

    @IngressRateLimit
    @PostMapping("/generate")
    public ResponseEntity<Result<GenerateSummaryResponse>> generateSummary(
            @PathVariable Long id,
            @RequestBody(required = false) GenerateSummaryRequest request) {
        GenerateSummaryResponse response = summaryService.generateSummary(id, request);
        HttpStatus status = response.reused() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(Result.ok(response));
    }

    @PatchMapping
    public Result<SmartSummaryView> updateSummary(
            @PathVariable Long id,
            @RequestBody @Valid UpdateSummaryRequest request) {
        return Result.ok(summaryService.updateSummary(id, request));
    }
}
