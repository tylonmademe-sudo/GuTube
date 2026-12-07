package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight, thread-safe, bounded in-memory observability store for GMIE 3.3.
 * Never touches {@code meetune_gmie.db}, never blocks UI/playback, and clearing it
 * clears only the diagnostic buffer.
 */
public final class GmieDiagnosticsRepository {
    public enum EngineState {
        IDLE,
        LEARNING,
        GENERATING_CANDIDATES,
        RANKING,
        UPDATING_FEED,
        REFRESHING_CACHE,
        ERROR,
        DISABLED
    }

    public static final class ChipDecisionRecord {
        @NonNull public final String label;
        public final boolean accepted;
        public final double confidence;
        public final double affinity;
        public final int positiveSignals;
        @NonNull public final String reason;

        public ChipDecisionRecord(
                @NonNull String label,
                boolean accepted,
                double confidence,
                double affinity,
                int positiveSignals,
                @NonNull String reason) {
            this.label = label;
            this.accepted = accepted;
            this.confidence = confidence;
            this.affinity = affinity;
            this.positiveSignals = positiveSignals;
            this.reason = reason;
        }
    }

    public static final class AdaptiveChipSnapshot {
        @NonNull public final List<String> coreChips;
        @NonNull public final List<String> activeAdaptiveChips;
        @NonNull public final List<ChipDecisionRecord> decisions;
        public final boolean changed;
        @NonNull public final String summaryReason;
        public final long evaluatedAtMs;

        public AdaptiveChipSnapshot(
                @NonNull List<String> coreChips,
                @NonNull List<String> activeAdaptiveChips,
                @NonNull List<ChipDecisionRecord> decisions,
                boolean changed,
                @NonNull String summaryReason,
                long evaluatedAtMs) {
            this.coreChips = Collections.unmodifiableList(new ArrayList<>(coreChips));
            this.activeAdaptiveChips = Collections.unmodifiableList(new ArrayList<>(activeAdaptiveChips));
            this.decisions = Collections.unmodifiableList(new ArrayList<>(decisions));
            this.changed = changed;
            this.summaryReason = summaryReason;
            this.evaluatedAtMs = evaluatedAtMs;
        }
    }

    public static final class PerformanceSnapshot {
        public final long lastCandidateDurationMs;
        public final long lastRankingDurationMs;
        public final long lastTotalLatencyMs;
        public final int cacheHits;
        public final int cacheMisses;
        public final int cacheStaleRefreshes;
        public final int deduplicatedRequests;
        public final int candidateSourceFailures;
        public final int errorCount;

        PerformanceSnapshot(
                long lastCandidateDurationMs,
                long lastRankingDurationMs,
                long lastTotalLatencyMs,
                int cacheHits,
                int cacheMisses,
                int cacheStaleRefreshes,
                int deduplicatedRequests,
                int candidateSourceFailures,
                int errorCount) {
            this.lastCandidateDurationMs = lastCandidateDurationMs;
            this.lastRankingDurationMs = lastRankingDurationMs;
            this.lastTotalLatencyMs = lastTotalLatencyMs;
            this.cacheHits = cacheHits;
            this.cacheMisses = cacheMisses;
            this.cacheStaleRefreshes = cacheStaleRefreshes;
            this.deduplicatedRequests = deduplicatedRequests;
            this.candidateSourceFailures = candidateSourceFailures;
            this.errorCount = errorCount;
        }

        public double cacheHitRate() {
            int total = cacheHits + cacheMisses;
            return total > 0 ? (double) cacheHits / (double) total : 0.0;
        }
    }

    public static final int MAX_EVENTS = 250;
    public static final int MAX_TRACES = 60;

    private static final GmieDiagnosticsRepository INSTANCE = new GmieDiagnosticsRepository();

    private final Object mLock = new Object();
    private final Deque<GmieDiagnosticEvent> mEvents = new ArrayDeque<>(MAX_EVENTS);
    private final Deque<GmieRecommendationTrace> mTraces = new ArrayDeque<>(MAX_TRACES);

    private volatile EngineState mEngineState = EngineState.IDLE;
    @NonNull private volatile String mActiveSurface = "HOME";
    private volatile long mLastUpdateMs = 0L;
    @Nullable private volatile String mLastError = null;
    @Nullable private volatile AdaptiveChipSnapshot mChipSnapshot = null;

    private final AtomicLong mLastCandidateDurationMs = new AtomicLong(0L);
    private final AtomicLong mLastRankingDurationMs = new AtomicLong(0L);
    private final AtomicLong mLastTotalLatencyMs = new AtomicLong(0L);
    private final AtomicInteger mCacheHits = new AtomicInteger(0);
    private final AtomicInteger mCacheMisses = new AtomicInteger(0);
    private final AtomicInteger mCacheStaleRefreshes = new AtomicInteger(0);
    private final AtomicInteger mDeduplicatedRequests = new AtomicInteger(0);
    private final AtomicInteger mCandidateSourceFailures = new AtomicInteger(0);
    private final AtomicInteger mErrorCount = new AtomicInteger(0);

    private GmieDiagnosticsRepository() {
    }

    @NonNull
    public static GmieDiagnosticsRepository instance() {
        return INSTANCE;
    }

    public void recordEvent(@NonNull GmieDiagnosticEvent event) {
        synchronized (mLock) {
            while (mEvents.size() >= MAX_EVENTS) {
                mEvents.removeFirst();
            }
            mEvents.addLast(event);
            if (event.category == Category.RECOMMENDATION_DELIVERY && event.outcome == GmieDiagnosticEvent.Outcome.SUCCESS) {
                mLastUpdateMs = event.timestampMs;
            }
            if (event.outcome == GmieDiagnosticEvent.Outcome.FAILED || event.category == Category.ERROR) {
                mErrorCount.incrementAndGet();
                mLastError = event.errorDetails != null ? event.errorDetails : event.explanation;
            }
        }
    }

    public void recordTraces(@NonNull List<GmieRecommendationTrace> traces) {
        if (traces.isEmpty()) return;
        synchronized (mLock) {
            for (GmieRecommendationTrace trace : traces) {
                while (mTraces.size() >= MAX_TRACES) {
                    mTraces.removeFirst();
                }
                mTraces.addLast(trace);
            }
        }
    }

    public void setEngineState(@NonNull EngineState state, @Nullable String surface) {
        mEngineState = state;
        if (surface != null && !surface.trim().isEmpty()) {
            mActiveSurface = surface.trim();
        }
    }

    @NonNull
    public EngineState getEngineState() {
        return mEngineState;
    }

    @NonNull
    public String getActiveSurface() {
        return mActiveSurface;
    }

    public long getLastUpdateMs() {
        return mLastUpdateMs;
    }

    @Nullable
    public String getLastError() {
        return mLastError;
    }

    public void setAdaptiveChipSnapshot(@NonNull AdaptiveChipSnapshot snapshot) {
        mChipSnapshot = snapshot;
    }

    @Nullable
    public AdaptiveChipSnapshot getAdaptiveChipSnapshot() {
        return mChipSnapshot;
    }

    public void recordCandidateDuration(long ms) {
        mLastCandidateDurationMs.set(Math.max(0L, ms));
    }

    public void recordRankingDuration(long ms) {
        mLastRankingDurationMs.set(Math.max(0L, ms));
    }

    public void recordTotalLatency(long ms) {
        mLastTotalLatencyMs.set(Math.max(0L, ms));
    }

    public void incrementCacheHit() {
        mCacheHits.incrementAndGet();
    }

    public void incrementCacheMiss() {
        mCacheMisses.incrementAndGet();
    }

    public void incrementCacheStaleRefresh() {
        mCacheStaleRefreshes.incrementAndGet();
    }

    public void incrementDeduplicatedRequest() {
        mDeduplicatedRequests.incrementAndGet();
    }

    public void incrementCandidateSourceFailure() {
        mCandidateSourceFailures.incrementAndGet();
    }

    @NonNull
    public List<GmieDiagnosticEvent> getRecentEvents(@Nullable Category filterCategory) {
        synchronized (mLock) {
            List<GmieDiagnosticEvent> out = new ArrayList<>(mEvents.size());
            for (GmieDiagnosticEvent e : mEvents) {
                if (filterCategory == null || e.category == filterCategory) {
                    out.add(e);
                }
            }
            Collections.reverse(out);
            return out;
        }
    }

    @NonNull
    public List<GmieRecommendationTrace> getRecentTraces() {
        synchronized (mLock) {
            List<GmieRecommendationTrace> out = new ArrayList<>(mTraces);
            Collections.reverse(out);
            return out;
        }
    }

    @NonNull
    public PerformanceSnapshot getPerformanceSnapshot() {
        return new PerformanceSnapshot(
                mLastCandidateDurationMs.get(),
                mLastRankingDurationMs.get(),
                mLastTotalLatencyMs.get(),
                mCacheHits.get(),
                mCacheMisses.get(),
                mCacheStaleRefreshes.get(),
                mDeduplicatedRequests.get(),
                mCandidateSourceFailures.get(),
                mErrorCount.get());
    }

    /** Clears only the in-memory diagnostic buffers and counters; never touches user history or SQLite. */
    public void clearDiagnostics() {
        synchronized (mLock) {
            mEvents.clear();
            mTraces.clear();
            mLastError = null;
        }
        mLastCandidateDurationMs.set(0L);
        mLastRankingDurationMs.set(0L);
        mLastTotalLatencyMs.set(0L);
        mCacheHits.set(0);
        mCacheMisses.set(0);
        mCacheStaleRefreshes.set(0);
        mDeduplicatedRequests.set(0);
        mCandidateSourceFailures.set(0);
        mErrorCount.set(0);
    }
}
