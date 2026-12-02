package com.interviewreplay.controller;

import com.interviewreplay.common.Result;
import com.interviewreplay.entity.dto.CreateQaRequest;
import com.interviewreplay.entity.dto.QaDeleted;
import com.interviewreplay.entity.dto.QaFilter;
import com.interviewreplay.entity.dto.QaItem;
import com.interviewreplay.entity.dto.QaList;
import com.interviewreplay.entity.dto.UpdateQaRequest;
import com.interviewreplay.service.QaService;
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
@RequestMapping("/api/v1/interviews/{id}/qas")
public class QaController {
    private final QaService qaService;

    public QaController(QaService qaService) {
        this.qaService = qaService;
    }

    @GetMapping
    public Result<QaList> listQas(@PathVariable Long id, QaFilter filter) {
        return Result.ok(qaService.listQas(id, filter));
    }

    @PostMapping
    public ResponseEntity<Result<QaItem>> createQa(
            @PathVariable Long id,
            @RequestBody @Valid CreateQaRequest request) {
        QaItem created = qaService.createQa(id, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(Result.ok(created));
    }

    @PatchMapping("/{qaId}")
    public Result<QaItem> updateQa(
            @PathVariable Long id,
            @PathVariable Long qaId,
            @RequestBody @Valid UpdateQaRequest request) {
        return Result.ok(qaService.updateQa(id, qaId, request));
    }

    @DeleteMapping("/{qaId}")
    public Result<QaDeleted> deleteQa(@PathVariable Long id, @PathVariable Long qaId) {
        return Result.ok(qaService.deleteQa(id, qaId));
    }
}
