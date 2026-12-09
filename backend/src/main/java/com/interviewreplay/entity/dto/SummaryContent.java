package com.interviewreplay.entity.dto;

import java.util.List;

/**
 * Unified structured JSON schema for Smart Summary across all interview scenes.
 */
public record SummaryContent(
        String overview,
        List<Chapter> chapters,
        List<TopicGroup> topicGroups,
        FollowUps followUps) {

    public record Chapter(
            String id,
            String title,
            String summary,
            Integer startSeqId,
            Integer endSeqId,
            Long startMs,
            Long endMs) {
    }

    public record TopicGroup(
            String name,
            List<String> points) {
    }

    public record FollowUps(
            List<ExplicitItem> explicitItems,
            List<ReviewClue> reviewClues) {
    }

    public record ExplicitItem(
            String id,
            String text,
            Integer startSeqId,
            Integer endSeqId,
            Long startMs,
            Long endMs) {
    }

    public record ReviewClue(
            String id,
            String text,
            String evidence,
            Integer startSeqId,
            Integer endSeqId,
            Long startMs,
            Long endMs) {
    }
}
