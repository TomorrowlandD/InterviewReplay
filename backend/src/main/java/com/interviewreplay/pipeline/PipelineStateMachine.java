package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStatus;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight pure-Java state transition matrix for InterviewRecord.analysisStatus and AnalysisJob.status.
 * Concurrency safety is enforced by database row locks and conditional CAS updates.
 */
public final class PipelineStateMachine {

    private static final Map<AnalysisStatus, Set<AnalysisStatus>> ANALYSIS_TRANSITIONS;
    private static final Map<JobStatus, Set<JobStatus>> JOB_TRANSITIONS;

    static {
        EnumMap<AnalysisStatus, Set<AnalysisStatus>> analysisMap = new EnumMap<>(AnalysisStatus.class);
        analysisMap.put(AnalysisStatus.PENDING, EnumSet.of(
                AnalysisStatus.TRANSCODING));
        analysisMap.put(AnalysisStatus.TRANSCODING, EnumSet.of(
                AnalysisStatus.TRANSCRIBING,
                AnalysisStatus.PROOFREADING,
                AnalysisStatus.READY_FOR_EXTRACT,
                AnalysisStatus.TRANSCRIBE_FAILED));
        analysisMap.put(AnalysisStatus.TRANSCRIBING, EnumSet.of(
                AnalysisStatus.PROOFREADING,
                AnalysisStatus.TRANSCRIBE_FAILED));
        analysisMap.put(AnalysisStatus.TRANSCRIBE_FAILED, EnumSet.of(
                AnalysisStatus.TRANSCODING));
        analysisMap.put(AnalysisStatus.PROOFREADING, EnumSet.of(
                AnalysisStatus.READY_FOR_EXTRACT,
                AnalysisStatus.PROOFREAD_FAILED));
        analysisMap.put(AnalysisStatus.PROOFREAD_FAILED, EnumSet.of(
                AnalysisStatus.PROOFREADING));
        analysisMap.put(AnalysisStatus.READY_FOR_EXTRACT, EnumSet.of(
                AnalysisStatus.PROOFREADING,
                AnalysisStatus.EXTRACTING));
        analysisMap.put(AnalysisStatus.EXTRACTING, EnumSet.of(
                AnalysisStatus.COMPLETED,
                AnalysisStatus.EXTRACT_FAILED));
        analysisMap.put(AnalysisStatus.EXTRACT_FAILED, EnumSet.of(
                AnalysisStatus.EXTRACTING));
        analysisMap.put(AnalysisStatus.COMPLETED, EnumSet.of(
                AnalysisStatus.EXTRACTING));
        ANALYSIS_TRANSITIONS = freezeMap(analysisMap);

        EnumMap<JobStatus, Set<JobStatus>> jobMap = new EnumMap<>(JobStatus.class);
        jobMap.put(JobStatus.QUEUED, EnumSet.of(
                JobStatus.RUNNING,
                JobStatus.CANCELLED,
                JobStatus.FAILED));
        jobMap.put(JobStatus.RUNNING, EnumSet.of(
                JobStatus.QUEUED,
                JobStatus.SUCCEEDED,
                JobStatus.FAILED,
                JobStatus.CANCELLED));
        jobMap.put(JobStatus.SUCCEEDED, EnumSet.noneOf(JobStatus.class));
        jobMap.put(JobStatus.FAILED, EnumSet.noneOf(JobStatus.class));
        jobMap.put(JobStatus.CANCELLED, EnumSet.noneOf(JobStatus.class));
        JOB_TRANSITIONS = freezeMap(jobMap);
    }

    private PipelineStateMachine() {
    }

    public static boolean canTransition(AnalysisStatus from, AnalysisStatus to) {
        if (from == null || to == null) {
            return false;
        }
        Set<AnalysisStatus> allowed = ANALYSIS_TRANSITIONS.get(from);
        return allowed != null && allowed.contains(to);
    }

    public static void assertTransition(AnalysisStatus from, AnalysisStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException("Illegal AnalysisStatus transition: " + from + " -> " + to);
        }
    }

    public static boolean canTransition(JobStatus from, JobStatus to) {
        if (from == null || to == null) {
            return false;
        }
        Set<JobStatus> allowed = JOB_TRANSITIONS.get(from);
        return allowed != null && allowed.contains(to);
    }

    public static void assertTransition(JobStatus from, JobStatus to) {
        if (!canTransition(from, to)) {
            throw new IllegalStateException("Illegal JobStatus transition: " + from + " -> " + to);
        }
    }

    public static boolean isTerminal(JobStatus status) {
        return status == JobStatus.SUCCEEDED
                || status == JobStatus.FAILED
                || status == JobStatus.CANCELLED;
    }

    private static <E extends Enum<E>> Map<E, Set<E>> freezeMap(EnumMap<E, Set<E>> source) {
        EnumMap<E, Set<E>> copy = new EnumMap<>(source);
        for (Map.Entry<E, Set<E>> entry : copy.entrySet()) {
            entry.setValue(Collections.unmodifiableSet(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }
}
