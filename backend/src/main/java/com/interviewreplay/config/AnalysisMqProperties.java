package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "analysis.mq")
public class AnalysisMqProperties {
    private String stage1Topic = "interview-analysis-stage1-topic";
    private String stage1ConsumerGroup = "interview-stage1-consumer-group";
    private int stage1ConsumeThreadMin = 2;
    private int stage1ConsumeThreadMax = 4;
    private long stage1ConsumeTimeoutMinutes = 60L;

    private String stage2Topic = "interview-analysis-stage2-topic";
    private String stage2ConsumerGroup = "interview-stage2-consumer-group";
    private int stage2ConsumeThreadMin = 4;
    private int stage2ConsumeThreadMax = 8;
    private long stage2ConsumeTimeoutMinutes = 15L;

    private int maxReconsumeTimes = 3;
    private int stage1MaxReconsumeTimes = 6;
    private long compensateIntervalMs = 10_000L;
    private long compensateDelaySeconds = 15L;
    private int compensateMaxRetries = 5;
    private int compensateBatchSize = 50;
}
