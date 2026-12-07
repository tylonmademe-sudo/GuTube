package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Structured, immutable diagnostic event emitted at real GMIE execution points.
 */
public final class GmieDiagnosticEvent {
    public enum Category {
        ENGINE_LIFECYCLE,
        TASTE_LEARNING,
        CANDIDATE_GENERATION,
        RANKING,
        RECOMMENDATION_DELIVERY,
        ADAPTIVE_CHIPS,
        SEARCH,
        MOOD,
        CACHE,
        PREFETCH,
        PLAYBACK,
        PERFORMANCE,
        ERROR
    }

    public enum Outcome {
        SUCCESS,
        SKIPPED,
        PARTIAL,
        FAILED
    }

    @NonNull public final String eventId;
    public final long timestampMs;
    @NonNull public final Category category;
    @NonNull public final String name;
    @NonNull public final String surface;
    @Nullable public final String requestId;
    @Nullable public final String contextSummary;
    public final long durationMs;
    @NonNull public final Outcome outcome;
    @NonNull public final String explanation;
    @Nullable public final String errorDetails;

    public GmieDiagnosticEvent(
            @NonNull String eventId,
            long timestampMs,
            @NonNull Category category,
            @NonNull String name,
            @NonNull String surface,
            @Nullable String requestId,
            @Nullable String contextSummary,
            long durationMs,
            @NonNull Outcome outcome,
            @NonNull String explanation,
            @Nullable String errorDetails) {
        this.eventId = eventId;
        this.timestampMs = timestampMs;
        this.category = category;
        this.name = name;
        this.surface = surface;
        this.requestId = requestId;
        this.contextSummary = contextSummary;
        this.durationMs = Math.max(0L, durationMs);
        this.outcome = outcome;
        this.explanation = explanation;
        this.errorDetails = errorDetails;
    }
}
