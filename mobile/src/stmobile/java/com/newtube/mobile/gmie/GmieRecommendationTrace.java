package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Inspectable decision trace for a single ranked recommendation, containing only
 * real score contributions and penalties computed by {@link MusicRecommendationRanker}.
 */
public final class GmieRecommendationTrace {
    @Nullable public final String itemId;
    @Nullable public final String title;
    @Nullable public final String artist;
    @NonNull public final String candidateSource;
    @NonNull public final String surface;
    @NonNull public final String metadataSummary;
    public final double tasteContribution;
    public final double moodContribution;
    public final double contextContribution;
    public final double discoveryContribution;
    public final double freshnessContribution;
    public final double explorationContribution;
    public final double negativePenalty;
    public final double repetitionPenalty;
    public final double variantPenalty;
    public final double finalScore;
    public final double confidence;
    public final int finalRank;
    @NonNull public final String selectionReason;

    public GmieRecommendationTrace(
            @Nullable String itemId,
            @Nullable String title,
            @Nullable String artist,
            @NonNull String candidateSource,
            @NonNull String surface,
            @NonNull String metadataSummary,
            double tasteContribution,
            double moodContribution,
            double contextContribution,
            double discoveryContribution,
            double freshnessContribution,
            double explorationContribution,
            double negativePenalty,
            double repetitionPenalty,
            double variantPenalty,
            double finalScore,
            double confidence,
            int finalRank,
            @NonNull String selectionReason) {
        this.itemId = itemId;
        this.title = title;
        this.artist = artist;
        this.candidateSource = candidateSource;
        this.surface = surface;
        this.metadataSummary = metadataSummary;
        this.tasteContribution = tasteContribution;
        this.moodContribution = moodContribution;
        this.contextContribution = contextContribution;
        this.discoveryContribution = discoveryContribution;
        this.freshnessContribution = freshnessContribution;
        this.explorationContribution = explorationContribution;
        this.negativePenalty = negativePenalty;
        this.repetitionPenalty = repetitionPenalty;
        this.variantPenalty = variantPenalty;
        this.finalScore = finalScore;
        this.confidence = confidence;
        this.finalRank = finalRank;
        this.selectionReason = selectionReason;
    }

    @NonNull
    public GmieRecommendationTrace withFinalRank(int rank) {
        return new GmieRecommendationTrace(
                itemId, title, artist, candidateSource, surface, metadataSummary,
                tasteContribution, moodContribution, contextContribution,
                discoveryContribution, freshnessContribution, explorationContribution,
                negativePenalty, repetitionPenalty, variantPenalty,
                finalScore, confidence, rank, selectionReason);
    }
}
