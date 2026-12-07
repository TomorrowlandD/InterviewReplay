package com.interviewreplay.pipeline;

/**
 * No-op implementation used when analysis.dedup.enabled=false.
 */
public class NoopContentDedupLockService implements ContentDedupLockService {

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    public LockHandle tryAcquire(Long userId, String audioMd5, Long audioFileSize) {
        return LockHandle.disabled();
    }

    @Override
    public void releaseSafely(LockHandle handle) {
        // no-op
    }
}
