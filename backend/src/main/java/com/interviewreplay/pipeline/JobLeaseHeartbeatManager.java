package com.interviewreplay.pipeline;

import com.interviewreplay.config.AnalysisRecoveryProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Lightweight in-memory registry and periodic heartbeat renewer for active RUNNING jobs.
 * Each entry binds (jobId -> executionVersion) so that:
 * - Renewal SQL strictly checks status='RUNNING' AND execution_version=expectedVersion.
 * - If renewal affects 0 rows (ownership lost to LeaseReaper or job finished), the entry is
 *   automatically unregistered.
 * - Unregistering in finally uses remove(jobId, expectedVersion) so an old thread never removes
 *   a newer execution version registered on the same JVM.
 */
@Component
public class JobLeaseHeartbeatManager {

    private static final Logger log = LoggerFactory.getLogger(JobLeaseHeartbeatManager.class);

    private final PipelineStore store;
    private final AnalysisRecoveryProperties properties;
    private final ConcurrentHashMap<Long, Integer> activeJobs = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler;
    private final boolean autoSchedule;

    @Autowired
    public JobLeaseHeartbeatManager(PipelineStore store, AnalysisRecoveryProperties properties) {
        this(store, properties, true);
    }

    JobLeaseHeartbeatManager(PipelineStore store, AnalysisRecoveryProperties properties, boolean autoSchedule) {
        this.store = store;
        this.properties = properties != null ? properties : new AnalysisRecoveryProperties();
        this.autoSchedule = autoSchedule;
        this.scheduler = autoSchedule
                ? Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "job-lease-heartbeat");
                    t.setDaemon(true);
                    return t;
                })
                : null;
    }

    @PostConstruct
    public void start() {
        if (!autoSchedule || scheduler == null || !properties.isLeaseEnabled()) {
            return;
        }
        long intervalMs = Math.max(100L, properties.getHeartbeatIntervalMs());
        scheduler.scheduleWithFixedDelay(this::renewActiveLeasesSafely, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        log.info("JobLeaseHeartbeatManager started (intervalMs={}, leaseDurationSeconds={})",
                intervalMs, properties.getLeaseDurationSeconds());
    }

    @PreDestroy
    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        activeJobs.clear();
    }

    public boolean isLeaseEnabled() {
        return properties.isLeaseEnabled();
    }

    public LocalDateTime computeLeaseExpireAt(LocalDateTime now) {
        if (!properties.isLeaseEnabled()) {
            return null;
        }
        long durationSeconds = Math.max(1L, properties.getLeaseDurationSeconds());
        return (now != null ? now : LocalDateTime.now()).plusSeconds(durationSeconds);
    }

    public void register(Long jobId, Integer expectedVersion) {
        if (!properties.isLeaseEnabled() || jobId == null || expectedVersion == null) {
            return;
        }
        activeJobs.put(jobId, expectedVersion);
    }

    public void unregister(Long jobId, Integer expectedVersion) {
        if (jobId == null || expectedVersion == null) {
            return;
        }
        activeJobs.remove(jobId, expectedVersion);
    }

    public boolean isRegistered(Long jobId, int expectedVersion) {
        return Integer.valueOf(expectedVersion).equals(activeJobs.get(jobId));
    }

    public int activeCount() {
        return activeJobs.size();
    }

    public int renewActiveLeases() {
        return renewActiveLeases(LocalDateTime.now());
    }

    public int renewActiveLeases(LocalDateTime now) {
        if (!properties.isLeaseEnabled() || activeJobs.isEmpty()) {
            return 0;
        }
        LocalDateTime newExpireAt = computeLeaseExpireAt(now);
        int renewed = 0;
        for (Map.Entry<Long, Integer> entry : activeJobs.entrySet()) {
            Long jobId = entry.getKey();
            Integer expectedVersion = entry.getValue();
            if (jobId == null || expectedVersion == null) {
                continue;
            }
            try {
                boolean ok = store.renewJobLease(jobId, expectedVersion, newExpireAt);
                if (ok) {
                    renewed++;
                } else {
                    activeJobs.remove(jobId, expectedVersion);
                    log.warn("Lease renewal lost ownership or job terminal; auto-unregistered jobId={}, version={}",
                            jobId, expectedVersion);
                }
            } catch (Exception ex) {
                log.warn("Lease renewal failed transiently for jobId={}, version={}: {}",
                        jobId, expectedVersion, ex.getMessage());
            }
        }
        return renewed;
    }

    private void renewActiveLeasesSafely() {
        try {
            renewActiveLeases();
        } catch (Exception ex) {
            log.warn("Unexpected error in JobLeaseHeartbeatManager tick: {}", ex.getMessage());
        }
    }
}
