package com.interviewreplay.pipeline;

import com.interviewreplay.config.AnalysisDedupProperties;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redisson-backed content deduplication lock with WatchDog auto-renewal (leaseTime = -1).
 */
public class RedissonContentDedupLockService implements ContentDedupLockService {

    private static final Logger log = LoggerFactory.getLogger(RedissonContentDedupLockService.class);

    private final RedissonClient redissonClient;
    private final AnalysisDedupProperties properties;

    public RedissonContentDedupLockService(
            RedissonClient redissonClient,
            AnalysisDedupProperties properties) {
        this.redissonClient = redissonClient;
        this.properties = properties;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public LockHandle tryAcquire(Long userId, String audioMd5, Long audioFileSize) {
        if (userId == null
                || audioMd5 == null
                || audioMd5.isBlank()
                || audioFileSize == null
                || audioFileSize <= 0) {
            return LockHandle.disabled();
        }
        String lockKey = buildLockKey(userId, audioMd5, audioFileSize);
        long waitSeconds = Math.max(0L, properties.getLockWaitSeconds());
        try {
            RLock lock = redissonClient.getLock(lockKey);
            boolean acquired = lock.tryLock(waitSeconds, -1L, TimeUnit.SECONDS);
            if (acquired) {
                return LockHandle.acquired(lockKey, lock);
            }
            return LockHandle.busy(lockKey);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting for content dedup lock key={}", lockKey);
            return LockHandle.busy(lockKey);
        } catch (RuntimeException ex) {
            log.warn("Redis unavailable while acquiring content dedup lock key={}, degrading to normal flow: {}",
                    lockKey, ex.getMessage());
            return LockHandle.degraded(lockKey);
        }
    }

    @Override
    public void releaseSafely(LockHandle handle) {
        if (handle == null || !handle.isAcquired() || !(handle.nativeLock() instanceof RLock lock)) {
            return;
        }
        try {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            } else {
                log.warn("Skip releasing content dedup lock key={} because it is no longer held by current thread",
                        handle.lockKey());
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to release content dedup lock key={}, ignoring to preserve committed state: {}",
                    handle.lockKey(), ex.getMessage());
        }
    }

    String buildLockKey(Long userId, String audioMd5, Long audioFileSize) {
        String prefix = properties.getLockKeyPrefix();
        if (prefix == null || prefix.isBlank()) {
            prefix = "lock:analysis:dedup";
        }
        return prefix + ":" + userId + ":" + audioMd5.trim() + ":" + audioFileSize;
    }
}
