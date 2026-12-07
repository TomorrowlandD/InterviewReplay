package com.interviewreplay.pipeline;

/**
 * Distributed mutex boundary for cross-job content-level deduplication keyed by
 * (userId, audioMd5, audioFileSize).
 */
public interface ContentDedupLockService {

    enum AcquireStatus {
        ACQUIRED,
        BUSY,
        DEGRADED,
        DISABLED
    }

    record LockHandle(AcquireStatus status, String lockKey, Object nativeLock) {
        public static LockHandle acquired(String lockKey, Object nativeLock) {
            return new LockHandle(AcquireStatus.ACQUIRED, lockKey, nativeLock);
        }

        public static LockHandle busy(String lockKey) {
            return new LockHandle(AcquireStatus.BUSY, lockKey, null);
        }

        public static LockHandle degraded(String lockKey) {
            return new LockHandle(AcquireStatus.DEGRADED, lockKey, null);
        }

        public static LockHandle disabled() {
            return new LockHandle(AcquireStatus.DISABLED, null, null);
        }

        public boolean isAcquired() {
            return status == AcquireStatus.ACQUIRED;
        }

        public boolean isBusy() {
            return status == AcquireStatus.BUSY;
        }

        public boolean isDegraded() {
            return status == AcquireStatus.DEGRADED;
        }

        public boolean isDisabled() {
            return status == AcquireStatus.DISABLED;
        }
    }

    boolean isEnabled();

    LockHandle tryAcquire(Long userId, String audioMd5, Long audioFileSize);

    void releaseSafely(LockHandle handle);
}
