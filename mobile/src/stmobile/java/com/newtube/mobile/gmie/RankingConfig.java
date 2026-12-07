package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;

/**
 * Configurable scoring weights and diversity bounds for GMIE 3.2 hybrid ranking.
 */
public final class RankingConfig {
    public final double tasteWeight;
    public final double moodWeight;
    public final double discoveryWeight;
    public final double contextWeight;
    public final double freshnessWeight;
    public final double explorationWeight;
    public final double negativePenaltyWeight;
    public final double repetitionPenaltyWeight;
    public final double variantPenaltyWeight;

    public final int topDiversityWindow;
    public final int maxPerArtistTopWindow;
    public final int maxPerArtistOverall;
    public final int maxPerAlbumTopWindow;
    public final int maxPerBaseTitleWindow;
    public final int maxFamiliarInTopWindow;

    public RankingConfig(
            double tasteWeight,
            double moodWeight,
            double discoveryWeight,
            double contextWeight,
            double freshnessWeight,
            double explorationWeight,
            double negativePenaltyWeight,
            double repetitionPenaltyWeight,
            double variantPenaltyWeight,
            int topDiversityWindow,
            int maxPerArtistTopWindow,
            int maxPerArtistOverall,
            int maxPerAlbumTopWindow,
            int maxPerBaseTitleWindow,
            int maxFamiliarInTopWindow) {
        this.tasteWeight = tasteWeight;
        this.moodWeight = moodWeight;
        this.discoveryWeight = discoveryWeight;
        this.contextWeight = contextWeight;
        this.freshnessWeight = freshnessWeight;
        this.explorationWeight = explorationWeight;
        this.negativePenaltyWeight = negativePenaltyWeight;
        this.repetitionPenaltyWeight = repetitionPenaltyWeight;
        this.variantPenaltyWeight = variantPenaltyWeight;
        this.topDiversityWindow = Math.max(1, topDiversityWindow);
        this.maxPerArtistTopWindow = Math.max(1, maxPerArtistTopWindow);
        this.maxPerArtistOverall = Math.max(1, maxPerArtistOverall);
        this.maxPerAlbumTopWindow = Math.max(1, maxPerAlbumTopWindow);
        this.maxPerBaseTitleWindow = Math.max(1, maxPerBaseTitleWindow);
        this.maxFamiliarInTopWindow = Math.max(1, maxFamiliarInTopWindow);
    }

    @NonNull
    public static RankingConfig forSurface(@NonNull RecommendationContext.Surface surface) {
        switch (surface) {
            case MOOD:
                return forMood();
            case SEARCH:
                return forSearch();
            case EXPLORE:
                return forExplore();
            case RADIO:
                return forRadio();
            case HOME:
            default:
                return forHome();
        }
    }

    @NonNull
    public static RankingConfig forHome() {
        return new RankingConfig(
                1.00, 0.35, 1.15, 0.85, 0.30, 0.35, 1.00, 1.00, 1.10,
                10, 2, 4, 2, 1, 5);
    }

    @NonNull
    public static RankingConfig forMood() {
        return new RankingConfig(
                0.85, 1.35, 1.05, 0.70, 0.25, 0.30, 1.00, 1.00, 1.10,
                10, 2, 4, 2, 1, 5);
    }

    @NonNull
    public static RankingConfig forSearch() {
        return new RankingConfig(
                0.85, 0.20, 1.25, 0.60, 0.25, 0.20, 1.00, 1.00, 1.20,
                10, 2, 4, 2, 1, 4);
    }

    @NonNull
    public static RankingConfig forExplore() {
        return new RankingConfig(
                0.80, 0.30, 1.45, 0.65, 0.55, 0.45, 1.00, 1.00, 1.15,
                10, 2, 3, 2, 1, 4);
    }

    @NonNull
    public static RankingConfig forRadio() {
        return new RankingConfig(
                0.90, 0.40, 1.20, 1.00, 0.25, 0.30, 1.00, 1.15, 1.15,
                10, 2, 4, 2, 1, 5);
    }
}
