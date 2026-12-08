package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.MultipartInitRequest;
import com.interviewreplay.entity.dto.MultipartInitResponse;
import com.interviewreplay.entity.dto.SignPartsRequest;
import com.interviewreplay.entity.dto.SignPartsResponse;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import com.interviewreplay.resilience.IngressRateLimit;
import com.interviewreplay.service.AudioService;
import com.interviewreplay.service.MultipartAudioUploadService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/interviews/{id}")
public class AudioController {
    private final AudioService audioService;
    private final MultipartAudioUploadService multipartAudioUploadService;

    public AudioController(
            AudioService audioService,
            MultipartAudioUploadService multipartAudioUploadService) {
        this.audioService = audioService;
        this.multipartAudioUploadService = multipartAudioUploadService;
    }

    @IngressRateLimit
    @PostMapping(value = "/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result<JobAccepted>> uploadAudio(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file) {
        JobAccepted accepted = audioService.uploadAudio(id, file);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Result.ok(accepted));
    }

    @PostMapping("/audio/multipart/init")
    public Result<MultipartInitResponse> initMultipartUpload(
            @PathVariable Long id,
            @Valid @RequestBody MultipartInitRequest request) {
        return Result.ok(multipartAudioUploadService.init(id, request));
    }

    @PostMapping("/audio/multipart/{uploadId}/sign-parts")
    public Result<SignPartsResponse> signMultipartParts(
            @PathVariable Long id,
            @PathVariable String uploadId,
            @Valid @RequestBody SignPartsRequest request) {
        return Result.ok(multipartAudioUploadService.signParts(id, uploadId, request));
    }

    @IngressRateLimit
    @PostMapping("/audio/multipart/{uploadId}/complete")
    public ResponseEntity<Result<JobAccepted>> completeMultipartUpload(
            @PathVariable Long id,
            @PathVariable String uploadId) {
        JobAccepted accepted = multipartAudioUploadService.complete(id, uploadId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Result.ok(accepted));
    }

    @GetMapping("/audio-url")
    public Result<PresignedUrlResult> getAudioUrl(@PathVariable Long id) {
        return Result.ok(audioService.getAudioUrl(id));
    }
}
