package com.interviewreplay.controller;

import com.interviewreplay.service.ExportService;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/interviews/{id}/export")
public class ExportController {
    private static final MediaType TEXT_MARKDOWN_UTF8 = MediaType.parseMediaType("text/markdown; charset=utf-8");

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    @GetMapping("/markdown")
    public ResponseEntity<byte[]> exportMarkdown(@PathVariable Long id) {
        ExportService.MarkdownExport export = exportService.exportMarkdown(id);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(TEXT_MARKDOWN_UTF8);
        headers.setContentDisposition(
                ContentDisposition.attachment()
                        .filename(export.filename(), StandardCharsets.UTF_8)
                        .build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(export.content().getBytes(StandardCharsets.UTF_8));
    }
}
