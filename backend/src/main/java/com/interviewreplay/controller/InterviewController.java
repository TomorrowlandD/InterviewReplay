package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.CreateInterviewRequest;
import com.interviewreplay.entity.dto.InterviewCreated;
import com.interviewreplay.entity.dto.InterviewDeleted;
import com.interviewreplay.entity.dto.InterviewDetail;
import com.interviewreplay.entity.dto.InterviewQuery;
import com.interviewreplay.entity.dto.InterviewSummary;
import com.interviewreplay.entity.dto.PageResult;
import com.interviewreplay.entity.dto.UpdateInterviewRequest;
import com.interviewreplay.service.InterviewService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/interviews")
public class InterviewController {
    private final InterviewService interviewService;

    public InterviewController(InterviewService interviewService) {
        this.interviewService = interviewService;
    }

    @GetMapping
    public Result<PageResult<InterviewSummary>> listInterviews(@Valid InterviewQuery query) {
        return Result.ok(interviewService.listInterviews(query));
    }

    @PostMapping
    public ResponseEntity<Result<InterviewCreated>> createInterview(
            @RequestBody @Valid CreateInterviewRequest request) {
        InterviewCreated created = interviewService.createInterview(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(Result.ok(created));
    }

    @GetMapping("/{id}")
    public Result<InterviewDetail> getInterview(@PathVariable Long id) {
        return Result.ok(interviewService.getInterviewDetail(id));
    }

    @PatchMapping("/{id}")
    public Result<InterviewDetail> updateInterview(
            @PathVariable Long id,
            @RequestBody @Valid UpdateInterviewRequest request) {
        return Result.ok(interviewService.updateInterview(id, request));
    }

    @DeleteMapping("/{id}")
    public Result<InterviewDeleted> deleteInterview(@PathVariable Long id) {
        return Result.ok(interviewService.deleteInterview(id));
    }
}
