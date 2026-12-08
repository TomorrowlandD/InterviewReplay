package com.interviewreplay.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

class RedisLuaTokenBucketRateLimiterIntegrationTest {

    private static final String REDIS_HOST = System.getProperty("test.redis.host", "127.0.0.1");
    private static final int REDIS_PORT = Integer.parseInt(System.getProperty("test.redis.port", "6379"));
    private static final String REDIS_ADDRESS = "redis://" + REDIS_HOST + ":" + REDIS_PORT;

    private static boolean isRedisReachable() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(REDIS_HOST, REDIS_PORT), 500);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static RedissonClient createClient() {
        Config config = new Config();
        config.useSingleServer()
                .setAddress(REDIS_ADDRESS)
                .setConnectionMinimumIdleSize(2)
                .setConnectionPoolSize(16)
                .setConnectTimeout(2_000)
                .setTimeout(2_000);
        return Redisson.create(config);
    }

    @Test
    void failOpensWhenRedisThrowsException() {
        RedissonClient client = mock(RedissonClient.class);
        RScript script = mock(RScript.class);
        when(client.getScript(StringCodec.INSTANCE)).thenReturn(script);
        when(script.eval(any(), anyString(), any(), anyList(), any(), any(), any()))
                .thenThrow(new RedisException("Redis connection lost"));

        RedisLuaTokenBucketRateLimiter limiter = new RedisLuaTokenBucketRateLimiter(client);
        assertThat(limiter.tryAcquire("rl:test:failopen", 10, 2.0)).isTrue();
    }

    @Test
    void enforcesStrictAtomicCapacityUnder50ConcurrentThreadsAndRefillsOverTime() throws Exception {
        assumeTrue(isRedisReachable(), "Local Redis not reachable at " + REDIS_ADDRESS + "; skipping Redis Lua IT");

        RedissonClient client = createClient();
        String key = "rl:test:atomic:" + UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(50);
        try {
            RedisLuaTokenBucketRateLimiter limiter = new RedisLuaTokenBucketRateLimiter(client);

            int threads = 50;
            int capacity = 10;
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger allowed = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>(threads);

            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (limiter.tryAcquire(key, capacity, 0.1)) {
                        allowed.incrementAndGet();
                    }
                }));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }

            assertThat(allowed.get()).isEqualTo(capacity);
            assertThat(client.getKeys().remainTimeToLive(key)).isGreaterThan(0L);

            // Refill check on a separate bucket with refill=2.0 tokens/sec
            String refillKey = "rl:test:refill:" + UUID.randomUUID();
            try {
                assertThat(limiter.tryAcquire(refillKey, 2, 2.0)).isTrue();
                assertThat(limiter.tryAcquire(refillKey, 2, 2.0)).isTrue();
                assertThat(limiter.tryAcquire(refillKey, 2, 2.0)).isFalse();

                Thread.sleep(1_150L);

                assertThat(limiter.tryAcquire(refillKey, 2, 2.0)).isTrue();
                assertThat(limiter.tryAcquire(refillKey, 2, 2.0)).isTrue();
                assertThat(limiter.tryAcquire(refillKey, 2, 2.0)).isFalse();
            } finally {
                client.getKeys().delete(refillKey);
            }
        } finally {
            client.getKeys().delete(key);
            pool.shutdownNow();
            client.shutdown();
        }
    }
}
