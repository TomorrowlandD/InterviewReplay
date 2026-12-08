package com.interviewreplay.common;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.List;

public enum QaCategory {
    SELF_INTRODUCTION("自我介绍"),
    PROJECT("项目深挖"),
    FUNDAMENTALS("基础知识"),
    SYSTEM_DESIGN("场景设计"),
    ALGORITHMS("编程算法"),
    ENGLISH_TEST("英语口试"),
    RESEARCH_PROJECT("科研项目"),
    MAJOR_FUNDAMENTALS("专业课基础"),
    COMPREHENSIVE_PLAN("综合素质"),
    CANDIDATE_QUESTIONS("反问"),
    OTHER("其他");

    private static final List<QaCategory> TECH_JOB_CATEGORIES = List.of(
            SELF_INTRODUCTION,
            PROJECT,
            FUNDAMENTALS,
            SYSTEM_DESIGN,
            ALGORITHMS,
            CANDIDATE_QUESTIONS,
            OTHER);

    private static final List<QaCategory> GRAD_CATEGORIES = List.of(
            SELF_INTRODUCTION,
            ENGLISH_TEST,
            RESEARCH_PROJECT,
            MAJOR_FUNDAMENTALS,
            COMPREHENSIVE_PLAN,
            CANDIDATE_QUESTIONS,
            OTHER);

    @EnumValue
    private final String label;

    QaCategory(String label) {
        this.label = label;
    }

    public static QaCategory fromLabel(String label) {
        for (QaCategory category : values()) {
            if (category.label.equals(label)) {
                return category;
            }
        }
        throw new IllegalArgumentException("未知问答分类");
    }

    public static List<QaCategory> forType(InterviewType type) {
        return InterviewType.orDefault(type) == InterviewType.GRAD_RECOMMENDATION
                ? GRAD_CATEGORIES
                : TECH_JOB_CATEGORIES;
    }

    /**
     * Normalizes occasional cross-scene synonymous categories returned by LLM instead of failing the batch.
     */
    public static QaCategory normalizeForType(QaCategory category, InterviewType type) {
        if (category == null) {
            return OTHER;
        }
        InterviewType effective = InterviewType.orDefault(type);
        if (effective == InterviewType.GRAD_RECOMMENDATION) {
            return switch (category) {
                case PROJECT -> RESEARCH_PROJECT;
                case FUNDAMENTALS -> MAJOR_FUNDAMENTALS;
                case SYSTEM_DESIGN, ALGORITHMS -> MAJOR_FUNDAMENTALS;
                default -> category;
            };
        }
        return switch (category) {
            case RESEARCH_PROJECT -> PROJECT;
            case MAJOR_FUNDAMENTALS -> FUNDAMENTALS;
            case ENGLISH_TEST, COMPREHENSIVE_PLAN -> OTHER;
            default -> category;
        };
    }

    @JsonValue
    public String label() {
        return label;
    }
}
