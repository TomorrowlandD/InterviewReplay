package com.interviewreplay.integration.llm;

import java.util.List;

public interface LlmClient {
    ProofreadResult proofreadTranscript(List<TranscriptPromptLine> lines);

    QaExtractResult extractQaList(List<TranscriptPromptLine> lines);
}
