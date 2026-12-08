package com.interviewreplay.common;

public enum InterviewType {
    TECH_JOB("技术求职"),
    GRAD_RECOMMENDATION("推免面试");

    private final String label;

    InterviewType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static InterviewType orDefault(InterviewType type) {
        return type == null ? TECH_JOB : type;
    }
}
