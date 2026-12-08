package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "analysis.recovery")
public class AnalysisRecoveryProperties {
    private boolean leaseEnabled = true;
    private long leaseDurationSeconds = 300L;
    private long heartbeatIntervalMs = 60_000L;
    private long reaperIntervalMs = 60_000L;
    private int reaperBatchSize = 50;
    private int maxRecoveryAttempts = 3;
}
