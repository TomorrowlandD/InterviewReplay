package com.interviewreplay.integration.llm;

import java.util.List;

public record SummaryGenerateResult(
        String overview,
        List<RawChapter> chapters,
        List<RawTopicGroup> topicGroups,
        List<RawExplicitItem> explicitItems,
        List<RawReviewClue> reviewClues,
        String promptVersion,
        Integer promptTokens,
        Integer completionTokens,
        String finishReason) {

    public record RawChapter(
            String title,
            String summary,
            int startSeqId,
            int endSeqId) {
    }

    public record RawTopicGroup(
            String name,
            List<String> points) {
    }

    public record RawExplicitItem(
            String text,
            Integer startSeqId,
            Integer endSeqId) {
    }

    public record RawReviewClue(
            String text,
            String evidence,
            Integer startSeqId,
            Integer endSeqId) {
    }
}
