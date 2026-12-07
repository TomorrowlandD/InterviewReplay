package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.config.AnalysisDedupProperties;
import com.interviewreplay.config.RedissonDedupConfig;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisConnectionException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class RedissonContentDedupLockServiceTest {

    private RedissonClient redissonClient;
    private RLock rLock;
    private AnalysisDedupProperties properties;
    private RedissonContentDedupLockService lockService;

    @BeforeEach
    void setUp() {
        redissonClient = mock(RedissonClient.class);
        rLock = mock(RLock.class);
        properties = new AnalysisDedupProperties();
        properties.setEnabled(true);
        properties.setLockWaitSeconds(3L);
        properties.setLockKeyPrefix("lock:analysis:dedup");
        lockService = new RedissonContentDedupLockService(redissonClient, properties);
    }

    @Test
    void acquiresLockWithWatchDogLeaseMinusOne() throws Exception {
        String expectedKey = "lock:analysis:dedup:1:abc123:4096";
        when(redissonClient.getLock(expectedKey)).thenReturn(rLock);
        when(rLock.tryLock(3L, -1L, TimeUnit.SECONDS)).thenReturn(true);

        ContentDedupLockService.LockHandle handle = lockService.tryAcquire(1L, "abc123", 4096L);

        assertThat(handle.isAcquired()).isTrue();
        assertThat(handle.lockKey()).isEqualTo(expectedKey);
        assertThat(handle.nativeLock()).isSameAs(rLock);
        verify(rLock).tryLock(3L, -1L, TimeUnit.SECONDS);
    }

    @Test
    void returnsBusyWhenLockIsHeldByAnotherWorker() throws Exception {
        String expectedKey = "lock:analysis:dedup:1:abc123:4096";
        when(redissonClient.getLock(expectedKey)).thenReturn(rLock);
        when(rLock.tryLock(3L, -1L, TimeUnit.SECONDS)).thenReturn(false);

        ContentDedupLockService.LockHandle handle = lockService.tryAcquire(1L, "abc123", 4096L);

        assertThat(handle.isBusy()).isTrue();
        assertThat(handle.isDegraded()).isFalse();
        assertThat(handle.lockKey()).isEqualTo(expectedKey);
    }

    @Test
    void degradesGracefullyWhenRedisThrowsConnectionException() throws Exception {
        String expectedKey = "lock:analysis:dedup:1:abc123:4096";
        when(redissonClient.getLock(expectedKey)).thenReturn(rLock);
        when(rLock.tryLock(3L, -1L, TimeUnit.SECONDS))
                .thenThrow(new RedisConnectionException("Unable to connect to 127.0.0.1:6379"));

        ContentDedupLockService.LockHandle handle = lockService.tryAcquire(1L, "abc123", 4096L);

        assertThat(handle.isDegraded()).isTrue();
        assertThat(handle.isBusy()).isFalse();
    }

    @Test
    void releaseSafelyUnlocksOnlyWhenHeldByCurrentThreadAndSwallowsExceptions() {
        ContentDedupLockService.LockHandle handle =
                ContentDedupLockService.LockHandle.acquired("lock:analysis:dedup:1:abc:10", rLock);

        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        lockService.releaseSafely(handle);
        verify(rLock).unlock();

        RLock lostLock = mock(RLock.class);
        when(lostLock.isHeldByCurrentThread()).thenReturn(false);
        lockService.releaseSafely(ContentDedupLockService.LockHandle.acquired("k2", lostLock));
        verify(lostLock, never()).unlock();

        RLock failingLock = mock(RLock.class);
        when(failingLock.isHeldByCurrentThread()).thenReturn(true);
        doThrow(new RedisConnectionException("connection reset")).when(failingLock).unlock();
        assertThatCode(() -> lockService.releaseSafely(
                ContentDedupLockService.LockHandle.acquired("k3", failingLock)))
                .doesNotThrowAnyException();
    }

    @Test
    void returnsDisabledWhenFingerprintIncomplete() {
        assertThat(lockService.tryAcquire(1L, null, 100L).isDisabled()).isTrue();
        assertThat(lockService.tryAcquire(1L, "  ", 100L).isDisabled()).isTrue();
        assertThat(lockService.tryAcquire(1L, "abc", 0L).isDisabled()).isTrue();
        verify(redissonClient, never()).getLock(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void contextStartsWithoutRedisWhenDedupDisabled() {
        new ApplicationContextRunner()
                .withUserConfiguration(TestPropsConfig.class, RedissonDedupConfig.class)
                .withPropertyValues(
                        "analysis.dedup.enabled=false",
                        "analysis.dedup.redis-address=redis://127.0.0.1:19999")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(RedissonClient.class);
                    assertThat(context).hasSingleBean(ContentDedupLockService.class);
                    assertThat(context.getBean(ContentDedupLockService.class))
                            .isInstanceOf(NoopContentDedupLockService.class);
                    assertThat(context.getBean(ContentDedupLockService.class).isEnabled()).isFalse();
                });
    }

    @Configuration
    @EnableConfigurationProperties(AnalysisDedupProperties.class)
    static class TestPropsConfig {
    }
}
