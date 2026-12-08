package com.interviewreplay.config;

import com.interviewreplay.resilience.NoopTokenBucketRateLimiter;
import com.interviewreplay.resilience.RedisLuaTokenBucketRateLimiter;
import com.interviewreplay.resilience.TokenBucketRateLimiter;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * Shared conditional Redisson wiring for both M2b content deduplication and M3 rate limiting.
 * Creates a single {@link RedissonClient} if either {@code analysis.dedup.enabled=true} or
 * {@code analysis.rate-limit.enabled=true}. When both are false, no Redis connection is opened.
 */
@Configuration
public class SharedRedissonConfig {

    private static final String DEFAULT_REDIS_ADDRESS = "redis://127.0.0.1:6379";
    private static final long DEFAULT_WATCHDOG_MS = 30_000L;

    public static class AnyRedisFeatureEnabledCondition extends AnyNestedCondition {
        public AnyRedisFeatureEnabledCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(prefix = "analysis.dedup", name = "enabled", havingValue = "true")
        static class DedupEnabled {
        }

        @ConditionalOnProperty(prefix = "analysis.rate-limit", name = "enabled", havingValue = "true")
        static class RateLimitEnabled {
        }
    }

    @Bean(destroyMethod = "shutdown")
    @Conditional(AnyRedisFeatureEnabledCondition.class)
    public RedissonClient sharedRedissonClient(
            AnalysisRedisProperties redisProperties,
            AnalysisDedupProperties dedupProperties) {
        String address = resolveAddress(redisProperties, dedupProperties);
        String password = resolvePassword(redisProperties, dedupProperties);
        int database = resolveDatabase(redisProperties, dedupProperties);
        long watchdogMs = resolveWatchdogTimeoutMs(redisProperties, dedupProperties);

        Config config = new Config();
        config.setLockWatchdogTimeout(Math.max(1_000L, watchdogMs));
        SingleServerConfig single = config.useSingleServer()
                .setAddress(address)
                .setDatabase(database)
                .setConnectionMinimumIdleSize(2)
                .setConnectionPoolSize(16)
                .setConnectTimeout(3_000)
                .setTimeout(3_000)
                .setRetryAttempts(1)
                .setRetryInterval(500);
        if (password != null && !password.isBlank()) {
            single.setPassword(password);
        }
        return Redisson.create(config);
    }

    @Bean
    @ConditionalOnProperty(prefix = "analysis.rate-limit", name = "enabled", havingValue = "true")
    public TokenBucketRateLimiter redisLuaTokenBucketRateLimiter(RedissonClient sharedRedissonClient) {
        return new RedisLuaTokenBucketRateLimiter(sharedRedissonClient);
    }

    @Bean
    @ConditionalOnMissingBean(TokenBucketRateLimiter.class)
    public TokenBucketRateLimiter noopTokenBucketRateLimiter() {
        return new NoopTokenBucketRateLimiter();
    }

    private static String resolveAddress(AnalysisRedisProperties redis, AnalysisDedupProperties dedup) {
        if (redis.getAddress() != null && !redis.getAddress().isBlank()
                && !DEFAULT_REDIS_ADDRESS.equals(redis.getAddress())) {
            return redis.getAddress();
        }
        if (dedup != null && dedup.getRedisAddress() != null && !dedup.getRedisAddress().isBlank()) {
            return dedup.getRedisAddress();
        }
        return redis.getAddress() != null && !redis.getAddress().isBlank()
                ? redis.getAddress()
                : DEFAULT_REDIS_ADDRESS;
    }

    private static String resolvePassword(AnalysisRedisProperties redis, AnalysisDedupProperties dedup) {
        if (redis.getPassword() != null && !redis.getPassword().isBlank()) {
            return redis.getPassword();
        }
        if (dedup != null && dedup.getRedisPassword() != null && !dedup.getRedisPassword().isBlank()) {
            return dedup.getRedisPassword();
        }
        return "";
    }

    private static int resolveDatabase(AnalysisRedisProperties redis, AnalysisDedupProperties dedup) {
        if (redis.getDatabase() != 0) {
            return redis.getDatabase();
        }
        return dedup != null ? dedup.getRedisDatabase() : 0;
    }

    private static long resolveWatchdogTimeoutMs(AnalysisRedisProperties redis, AnalysisDedupProperties dedup) {
        if (redis.getLockWatchdogTimeoutMs() != DEFAULT_WATCHDOG_MS) {
            return redis.getLockWatchdogTimeoutMs();
        }
        if (dedup != null && dedup.getLockWatchdogTimeoutMs() != DEFAULT_WATCHDOG_MS) {
            return dedup.getLockWatchdogTimeoutMs();
        }
        return redis.getLockWatchdogTimeoutMs();
    }
}
