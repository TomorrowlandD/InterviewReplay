package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.SaveTranscriptRequest;
import com.interviewreplay.entity.dto.TranscriptSaved;
import com.interviewreplay.entity.dto.TranscriptView;
import com.interviewreplay.service.TranscriptService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/interviews/{id}/transcript")
public class TranscriptController {
    private final TranscriptService transcriptService;

    public TranscriptController(TranscriptService transcriptService) {
        this.transcriptService = transcriptService;
    }

    @GetMapping
    public Result<TranscriptView> getTranscript(@PathVariable Long id) {
        return Result.ok(transcriptService.getTranscript(id));
    }

    @PutMapping
    public Result<TranscriptSaved> saveTranscript(
            @PathVariable Long id,
            @RequestBody @Valid SaveTranscriptRequest request) {
        return Result.ok(transcriptService.saveTranscript(id, request));
    }
}
