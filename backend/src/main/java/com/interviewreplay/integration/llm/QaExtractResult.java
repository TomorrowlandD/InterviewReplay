package com.interviewreplay.integration.llm;

import java.util.List;

public record QaExtractResult(
        List<ExtractedQa> items,
        Integer promptTokens,
        Integer completionTokens,
        String finishReason) {
}
