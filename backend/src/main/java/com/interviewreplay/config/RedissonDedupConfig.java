package com.interviewreplay.config;

import com.interviewreplay.pipeline.ContentDedupLockService;
import com.interviewreplay.pipeline.NoopContentDedupLockService;
import com.interviewreplay.pipeline.RedissonContentDedupLockService;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Conditional Redisson wiring for content-level deduplication.
 * When analysis.dedup.enabled=false (default), no RedissonClient is created and Redis is not required.
 */
@Configuration
public class RedissonDedupConfig {

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnProperty(prefix = "analysis.dedup", name = "enabled", havingValue = "true")
    public RedissonClient dedupRedissonClient(AnalysisDedupProperties properties) {
        Config config = new Config();
        config.setLockWatchdogTimeout(Math.max(1_000L, properties.getLockWatchdogTimeoutMs()));
        SingleServerConfig single = config.useSingleServer()
                .setAddress(properties.getRedisAddress())
                .setDatabase(properties.getRedisDatabase())
                .setConnectionMinimumIdleSize(2)
                .setConnectionPoolSize(16)
                .setConnectTimeout(3_000)
                .setTimeout(3_000)
                .setRetryAttempts(1)
                .setRetryInterval(500);
        if (properties.getRedisPassword() != null && !properties.getRedisPassword().isBlank()) {
            single.setPassword(properties.getRedisPassword());
        }
        return Redisson.create(config);
    }

    @Bean
    @ConditionalOnProperty(prefix = "analysis.dedup", name = "enabled", havingValue = "true")
    public ContentDedupLockService redissonContentDedupLockService(
            RedissonClient dedupRedissonClient,
            AnalysisDedupProperties properties) {
        return new RedissonContentDedupLockService(dedupRedissonClient, properties);
    }

    @Bean
    @ConditionalOnMissingBean(ContentDedupLockService.class)
    public ContentDedupLockService noopContentDedupLockService() {
        return new NoopContentDedupLockService();
    }
}
