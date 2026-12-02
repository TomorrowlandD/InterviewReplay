package com.interviewreplay.common;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;

public enum QaCategory {
    SELF_INTRODUCTION("自我介绍"),
    PROJECT("项目深挖"),
    FUNDAMENTALS("基础知识"),
    SYSTEM_DESIGN("场景设计"),
    ALGORITHMS("编程算法"),
    CANDIDATE_QUESTIONS("反问"),
    OTHER("其他");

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

    @JsonValue
    public String label() {
        return label;
    }
}
