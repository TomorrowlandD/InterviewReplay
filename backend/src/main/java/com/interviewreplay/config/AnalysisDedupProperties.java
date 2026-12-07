package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "analysis.dedup")
public class AnalysisDedupProperties {
    private boolean enabled = false;
    private String redisAddress = "redis://127.0.0.1:6379";
    private String redisPassword = "";
    private int redisDatabase = 0;
    private long lockWaitSeconds = 3L;
    private long lockWatchdogTimeoutMs = 30_000L;
    private String lockKeyPrefix = "lock:analysis:dedup";
}
