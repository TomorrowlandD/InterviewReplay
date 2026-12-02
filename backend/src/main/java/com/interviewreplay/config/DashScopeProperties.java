package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("interview-replay.dashscope")
public class DashScopeProperties {
    private String apiKey;
    private String baseUrl;
    private String model;
}
