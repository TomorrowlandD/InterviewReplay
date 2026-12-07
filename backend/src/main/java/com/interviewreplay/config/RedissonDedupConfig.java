package com.interviewreplay.config;

import com.interviewreplay.pipeline.ContentDedupLockService;
import com.interviewreplay.pipeline.NoopContentDedupLockService;
import com.interviewreplay.pipeline.RedissonContentDedupLockService;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Conditional dedup lock service wiring reusing the shared {@link RedissonClient}
 * from {@link SharedRedissonConfig}.
 */
@Configuration
public class RedissonDedupConfig {

    @Bean
    @ConditionalOnProperty(prefix = "analysis.dedup", name = "enabled", havingValue = "true")
    public ContentDedupLockService redissonContentDedupLockService(
            RedissonClient sharedRedissonClient,
            AnalysisDedupProperties properties) {
        return new RedissonContentDedupLockService(sharedRedissonClient, properties);
    }

    @Bean
    @ConditionalOnMissingBean(ContentDedupLockService.class)
    public ContentDedupLockService noopContentDedupLockService() {
        return new NoopContentDedupLockService();
    }
}
