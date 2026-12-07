package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "analysis.rate-limit")
public class AnalysisRateLimitProperties {
    private boolean enabled = false;
    private String keyPrefix = "rl";
    private Ingress ingress = new Ingress();
    private Egress egress = new Egress();

    @Getter
    @Setter
    public static class Ingress {
        private double capacity = 10.0;
        private double refillTokensPerSecond = 2.0;
    }

    @Getter
    @Setter
    public static class Egress {
        private double asrCapacity = 4.0;
        private double asrRefillTokensPerSecond = 1.0;
        private double llmCapacity = 6.0;
        private double llmRefillTokensPerSecond = 2.0;
        private long maxWaitMs = 2_000L;
        private long pollIntervalMs = 200L;
    }
}
