package com.interviewreplay.integration.llm;

import com.interviewreplay.common.InterviewType;
import java.util.List;
import java.util.Map;

public interface LlmClient {
    ProofreadResult proofreadTranscript(List<TranscriptPromptLine> lines);

    default ProofreadResult proofreadTranscript(List<TranscriptPromptLine> lines, InterviewType interviewType) {
        return proofreadTranscript(lines);
    }

    QaExtractResult extractQaList(List<TranscriptPromptLine> lines);

    default QaExtractResult extractQaList(
            List<TranscriptPromptLine> lines,
            InterviewType interviewType,
            Map<String, String> speakerMapping) {
        return extractQaList(lines);
    }

    default SummaryGenerateResult generateSummary(
            List<TranscriptPromptLine> lines,
            InterviewType interviewType,
            Map<String, String> speakerMapping) {
        throw new UnsupportedOperationException("generateSummary not implemented");
    }
}
