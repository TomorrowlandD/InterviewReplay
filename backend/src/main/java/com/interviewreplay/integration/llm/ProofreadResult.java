package com.interviewreplay.integration.llm;

import java.util.List;

public record ProofreadResult(
        List<TranscriptPatch> patches,
        Integer promptTokens,
        Integer completionTokens) {
}
