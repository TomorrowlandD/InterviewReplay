package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.service.AudioService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/interviews/{id}")
public class AudioController {
    private final AudioService audioService;

    public AudioController(AudioService audioService) {
        this.audioService = audioService;
    }

    @PostMapping(value = "/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result<JobAccepted>> uploadAudio(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file) {
        JobAccepted accepted = audioService.uploadAudio(id, file);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Result.ok(accepted));
    }

    @GetMapping("/audio-url")
    public Result<PresignedUrlResult> getAudioUrl(@PathVariable Long id) {
        return Result.ok(audioService.getAudioUrl(id));
    }
}
