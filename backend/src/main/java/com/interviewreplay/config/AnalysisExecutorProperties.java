package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("interview-replay.executor")
public class AnalysisExecutorProperties {
    private int corePoolSize;
    private int maxPoolSize;
    private int queueCapacity;
}
