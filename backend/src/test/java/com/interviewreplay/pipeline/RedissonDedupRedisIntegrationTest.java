package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.interviewreplay.config.AnalysisDedupProperties;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;

/**
 * Real local Redis verification for Redisson WatchDog renewal, client crash TTL expiry,
 * and mid-execution lock loss safety. Runs automatically when local Redis (127.0.0.1:6379)
 * is reachable; skips cleanly otherwise so unit test suites remain zero-dependency.
 */
class RedissonDedupRedisIntegrationTest {

    private static final String REDIS_HOST = System.getProperty("test.redis.host", "127.0.0.1");
    private static final int REDIS_PORT = Integer.parseInt(System.getProperty("test.redis.port", "6379"));
    private static final String REDIS_ADDRESS = "redis://" + REDIS_HOST + ":" + REDIS_PORT;

    @BeforeAll
    static void assumeLocalRedisReachable() {
        assumeTrue(isRedisReachable(), "Local Redis not reachable at " + REDIS_ADDRESS + "; skipping Redis IT");
    }

    private static boolean isRedisReachable() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(REDIS_HOST, REDIS_PORT), 500);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static RedissonClient createClient(long watchdogTimeoutMs) {
        Config config = new Config();
        config.setLockWatchdogTimeout(watchdogTimeoutMs);
        config.useSingleServer()
                .setAddress(REDIS_ADDRESS)
                .setConnectionMinimumIdleSize(1)
                .setConnectionPoolSize(4)
                .setConnectTimeout(2_000)
                .setTimeout(2_000);
        return Redisson.create(config);
    }

    @Test
    void watchDogRenewsLeaseBeyondTimeoutAndBlocksCompetitor() throws Exception {
        RedissonClient client = createClient(3_000L);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        String md5 = "wd-" + UUID.randomUUID().toString().replace("-", "");
        try {
            AnalysisDedupProperties props = new AnalysisDedupProperties();
            props.setEnabled(true);
            props.setLockWaitSeconds(1L);
            props.setLockWatchdogTimeoutMs(3_000L);
            RedissonContentDedupLockService lockService = new RedissonContentDedupLockService(client, props);

            ContentDedupLockService.LockHandle handle = lockService.tryAcquire(9901L, md5, 1024L);
            assertThat(handle.isAcquired()).isTrue();
            try {
                // Hold longer than single watchdog lease (3s) -> WatchDog must auto-renew
                Thread.sleep(4_500L);

                RLock rLock = client.getLock(handle.lockKey());
                assertThat(rLock.isLocked()).isTrue();
                assertThat(rLock.remainTimeToLive()).isGreaterThan(0L);

                Future<ContentDedupLockService.LockHandle> competitor = executor.submit(
                        () -> lockService.tryAcquire(9901L, md5, 1024L));
                assertThat(competitor.get(5, TimeUnit.SECONDS).isBusy()).isTrue();
            } finally {
                lockService.releaseSafely(handle);
            }

            assertThat(client.getLock(handle.lockKey()).isLocked()).isFalse();
        } finally {
            executor.shutdownNow();
            client.shutdown();
        }
    }

    @Test
    void lockExpiresAutomaticallyAfterClientCrashWithoutUnlock() throws Exception {
        String md5 = "crash-" + UUID.randomUUID().toString().replace("-", "");
        RedissonClient crashedClient = createClient(2_000L);
        RedissonClient survivorClient = createClient(2_000L);
        try {
            AnalysisDedupProperties props = new AnalysisDedupProperties();
            props.setEnabled(true);
            props.setLockWaitSeconds(4L);
            props.setLockWatchdogTimeoutMs(2_000L);

            RedissonContentDedupLockService crashedService = new RedissonContentDedupLockService(crashedClient, props);
            ContentDedupLockService.LockHandle crashedHandle = crashedService.tryAcquire(9902L, md5, 2048L);
            assertThat(crashedHandle.isAcquired()).isTrue();

            // Simulate abrupt client exit without unlock -> WatchDog stops renewing
            crashedClient.shutdown();

            RedissonContentDedupLockService survivorService = new RedissonContentDedupLockService(survivorClient, props);
            ContentDedupLockService.LockHandle survivorHandle = survivorService.tryAcquire(9902L, md5, 2048L);
            assertThat(survivorHandle.isAcquired()).isTrue();
            survivorService.releaseSafely(survivorHandle);
        } finally {
            if (!crashedClient.isShutdown()) {
                crashedClient.shutdown();
            }
            survivorClient.shutdown();
        }
    }

    @Test
    void lockLossMidExecutionDoesNotDeleteAnotherHoldersLock() throws Exception {
        String md5 = "lost-" + UUID.randomUUID().toString().replace("-", "");
        RedissonClient clientA = createClient(3_000L);
        RedissonClient clientB = createClient(3_000L);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            AnalysisDedupProperties props = new AnalysisDedupProperties();
            props.setEnabled(true);
            props.setLockWaitSeconds(2L);
            RedissonContentDedupLockService serviceA = new RedissonContentDedupLockService(clientA, props);
            RedissonContentDedupLockService serviceB = new RedissonContentDedupLockService(clientB, props);

            ContentDedupLockService.LockHandle handleA = serviceA.tryAcquire(9903L, md5, 4096L);
            assertThat(handleA.isAcquired()).isTrue();

            // Simulate lock expiration/eviction in Redis while worker A is still running
            assertThat(clientA.getKeys().delete(handleA.lockKey())).isEqualTo(1L);

            // Worker B acquires the same lock on another thread/client
            CountDownLatch bAcquired = new CountDownLatch(1);
            CountDownLatch allowBRelease = new CountDownLatch(1);
            Future<Boolean> bTask = executor.submit(() -> {
                ContentDedupLockService.LockHandle handleB = serviceB.tryAcquire(9903L, md5, 4096L);
                assertThat(handleB.isAcquired()).isTrue();
                bAcquired.countDown();
                allowBRelease.await(5, TimeUnit.SECONDS);
                boolean stillHeldByB = ((RLock) handleB.nativeLock()).isHeldByCurrentThread();
                serviceB.releaseSafely(handleB);
                return stillHeldByB;
            });

            assertThat(bAcquired.await(5, TimeUnit.SECONDS)).isTrue();

            // Worker A finishes and calls releaseSafely -> must NOT delete Worker B's lock
            serviceA.releaseSafely(handleA);
            assertThat(clientB.getLock(handleA.lockKey()).isLocked()).isTrue();

            allowBRelease.countDown();
            assertThat(bTask.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(clientB.getLock(handleA.lockKey()).isLocked()).isFalse();
        } finally {
            executor.shutdownNow();
            clientA.shutdown();
            clientB.shutdown();
        }
    }
}
