package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "analysis.redis")
public class AnalysisRedisProperties {
    private String address = "redis://127.0.0.1:6379";
    private String password = "";
    private int database = 0;
    private long lockWatchdogTimeoutMs = 30_000L;
}
