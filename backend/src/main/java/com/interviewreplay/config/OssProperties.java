package com.interviewreplay.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("interview-replay.oss")
public class OssProperties {
    private String endpoint;
    private String bucketName;
    private String accessKeyId;
    private String accessKeySecret;
    private String region;
    private Duration signedUrlTtl = Duration.ofMinutes(30);
    private int partSize = 5 * 1024 * 1024;
    private long maxMultipartFileSize = 2L * 1024 * 1024 * 1024;
    private Duration partSignedUrlTtl = Duration.ofMinutes(15);
    private Duration sessionTtl = Duration.ofHours(24);
    private Duration completingTimeout = Duration.ofMinutes(2);
}
