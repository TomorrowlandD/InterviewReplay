package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "analysis.retry")
public class AnalysisRetryProperties {
    private boolean enabled = true;
    private int maxRetries = 2;
    private long baseDelayMs = 500L;
    private long maxDelayMs = 4_000L;
}
