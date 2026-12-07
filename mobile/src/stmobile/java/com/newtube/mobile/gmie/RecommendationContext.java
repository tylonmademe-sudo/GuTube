package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;

/**
 * Immutable recommendation context shared across all GuTube Music surfaces
 * (Home, Mood, Search, Explore, Radio).
 */
public final class RecommendationContext {
    public enum Surface {
        HOME,
        MOOD,
        SEARCH,
        EXPLORE,
        RADIO
    }

    @NonNull public final Surface surface;
    @NonNull public final String accountKey;
    @Nullable public final String moodTitle;
    @Nullable public final String searchQuery;
    @Nullable public final SessionContext sessionContext;
    public final long tasteGeneration;
    public final long nowMs;

    private RecommendationContext(
            @NonNull Surface surface,
            @NonNull String accountKey,
            @Nullable String moodTitle,
            @Nullable String searchQuery,
            @Nullable SessionContext sessionContext,
            long tasteGeneration,
            long nowMs) {
        this.surface = surface;
        this.accountKey = accountKey;
        this.moodTitle = GmieModels.emptyToNull(moodTitle);
        this.searchQuery = GmieModels.emptyToNull(searchQuery);
        this.sessionContext = sessionContext;
        this.tasteGeneration = tasteGeneration;
        this.nowMs = nowMs;
    }

    @NonNull
    public static RecommendationContext forHome(
            @NonNull String accountKey,
            @Nullable SessionContext session,
            long tasteGeneration,
            long nowMs) {
        return new RecommendationContext(Surface.HOME, accountKey, null, null, session, tasteGeneration, nowMs);
    }

    @NonNull
    public static RecommendationContext forMood(
            @NonNull String accountKey,
            @Nullable String moodTitle,
            @Nullable SessionContext session,
            long tasteGeneration,
            long nowMs) {
        return new RecommendationContext(Surface.MOOD, accountKey, moodTitle, null, session, tasteGeneration, nowMs);
    }

    @NonNull
    public static RecommendationContext forSearch(
            @NonNull String accountKey,
            @Nullable String searchQuery,
            @Nullable SessionContext session,
            long tasteGeneration,
            long nowMs) {
        return new RecommendationContext(Surface.SEARCH, accountKey, null, searchQuery, session, tasteGeneration, nowMs);
    }

    @NonNull
    public static RecommendationContext forExplore(
            @NonNull String accountKey,
            @Nullable SessionContext session,
            long tasteGeneration,
            long nowMs) {
        return new RecommendationContext(Surface.EXPLORE, accountKey, null, null, session, tasteGeneration, nowMs);
    }

    @NonNull
    public static RecommendationContext forRadio(
            @NonNull String accountKey,
            @Nullable SessionContext session,
            long tasteGeneration,
            long nowMs) {
        return new RecommendationContext(Surface.RADIO, accountKey, null, null, session, tasteGeneration, nowMs);
    }
}
