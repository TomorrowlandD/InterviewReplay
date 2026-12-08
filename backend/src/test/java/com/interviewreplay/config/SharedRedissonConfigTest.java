package com.interviewreplay.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.interviewreplay.pipeline.ContentDedupLockService;
import com.interviewreplay.pipeline.NoopContentDedupLockService;
import com.interviewreplay.resilience.NoopTokenBucketRateLimiter;
import com.interviewreplay.resilience.RedisLuaTokenBucketRateLimiter;
import com.interviewreplay.resilience.TokenBucketRateLimiter;
import java.net.InetSocketAddress;
import java.net.Socket;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class SharedRedissonConfigTest {

    private static final String REDIS_HOST = System.getProperty("test.redis.host", "127.0.0.1");
    private static final int REDIS_PORT = Integer.parseInt(System.getProperty("test.redis.port", "6379"));

    @Configuration
    @EnableConfigurationProperties({
            AnalysisRedisProperties.class,
            AnalysisDedupProperties.class,
            AnalysisRateLimitProperties.class
    })
    static class TestPropsConfig {
    }

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestPropsConfig.class, SharedRedissonConfig.class, RedissonDedupConfig.class);

    @Test
    void createsNoRedissonClientWhenBothDedupAndRateLimitDisabledEvenWithoutRedis() {
        contextRunner
                .withPropertyValues(
                        "analysis.dedup.enabled=false",
                        "analysis.rate-limit.enabled=false",
                        "analysis.redis.address=redis://127.0.0.1:16399")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(RedissonClient.class);
                    assertThat(context).hasSingleBean(ContentDedupLockService.class);
                    assertThat(context.getBean(ContentDedupLockService.class))
                            .isInstanceOf(NoopContentDedupLockService.class);
                    assertThat(context).hasSingleBean(TokenBucketRateLimiter.class);
                    assertThat(context.getBean(TokenBucketRateLimiter.class))
                            .isInstanceOf(NoopTokenBucketRateLimiter.class);
                });
    }

    @Test
    void createsSharedRedissonClientWhenOnlyRateLimitEnabled() {
        assumeTrue(isRedisReachable(), "Local Redis not reachable; skipping shared Redisson wiring IT");

        contextRunner
                .withPropertyValues(
                        "analysis.dedup.enabled=false",
                        "analysis.rate-limit.enabled=true",
                        "analysis.redis.address=redis://" + REDIS_HOST + ":" + REDIS_PORT)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RedissonClient.class);
                    assertThat(context.getBean(ContentDedupLockService.class))
                            .isInstanceOf(NoopContentDedupLockService.class);
                    assertThat(context.getBean(TokenBucketRateLimiter.class))
                            .isInstanceOf(RedisLuaTokenBucketRateLimiter.class);
                });
    }

    private static boolean isRedisReachable() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(REDIS_HOST, REDIS_PORT), 500);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }
}
