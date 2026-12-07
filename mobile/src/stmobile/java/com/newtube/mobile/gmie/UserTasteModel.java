package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * Immutable data models for GMIE Phase 2 Adaptive Learning Engine.
 */
public final class UserTasteModel {
    private UserTasteModel() {
    }

    public static final class EntityType {
        public static final String TRACK = "TRACK";
        public static final String ARTIST = "ARTIST";
        public static final String ALBUM = "ALBUM";
        public static final String STYLE = "STYLE";

        private EntityType() {
        }
    }

    public static final class EntityRef {
        @NonNull public final String entityType;
        @NonNull public final String entityId;
        @Nullable public final String displayName;
        public final double weightMultiplier;

        public EntityRef(
                @NonNull String entityType,
                @NonNull String entityId,
                @Nullable String displayName,
                double weightMultiplier) {
            this.entityType = entityType;
            this.entityId = entityId;
            this.displayName = GmieModels.emptyToNull(displayName);
            this.weightMultiplier = weightMultiplier;
        }
    }

    public static final class SignalDelta {
        public final double rawWeight;
        public final int playDelta;
        public final int completionDelta;
        public final int likeDelta;
        public final int dislikeDelta;
        public final int saveDelta;
        public final int skipDelta;
        public final int replayDelta;
        public final int searchDelta;
        @NonNull public final String reasonTag;

        public SignalDelta(
                double rawWeight,
                int playDelta,
                int completionDelta,
                int likeDelta,
                int dislikeDelta,
                int saveDelta,
                int skipDelta,
                int replayDelta,
                int searchDelta,
                @NonNull String reasonTag) {
            this.rawWeight = rawWeight;
            this.playDelta = playDelta;
            this.completionDelta = completionDelta;
            this.likeDelta = likeDelta;
            this.dislikeDelta = dislikeDelta;
            this.saveDelta = saveDelta;
            this.skipDelta = skipDelta;
            this.replayDelta = replayDelta;
            this.searchDelta = searchDelta;
            this.reasonTag = reasonTag;
        }
    }

    public static final class TastePreference {
        @NonNull public final String accountKey;
        @NonNull public final String entityType;
        @NonNull public final String entityId;
        @Nullable public final String displayName;
        public final double shortTermScore;
        public final double longTermScore;
        public final double positiveWeight;
        public final double negativeWeight;
        public final int evidenceCount;
        public final int playSignals;
        public final int completionSignals;
        public final int likeSignals;
        public final int dislikeSignals;
        public final int saveSignals;
        public final int skipSignals;
        public final int replaySignals;
        public final int searchSignals;
        public final double confidence;
        public final double affinityScore;
        public final long lastSignalAt;
        public final long lastDecayedAt;
        @Nullable public final String explanationJson;

        public TastePreference(
                @NonNull String accountKey,
                @NonNull String entityType,
                @NonNull String entityId,
                @Nullable String displayName,
                double shortTermScore,
                double longTermScore,
                double positiveWeight,
                double negativeWeight,
                int evidenceCount,
                int playSignals,
                int completionSignals,
                int likeSignals,
                int dislikeSignals,
                int saveSignals,
                int skipSignals,
                int replaySignals,
                int searchSignals,
                double confidence,
                double affinityScore,
                long lastSignalAt,
                long lastDecayedAt,
                @Nullable String explanationJson) {
            this.accountKey = accountKey;
            this.entityType = entityType;
            this.entityId = entityId;
            this.displayName = displayName;
            this.shortTermScore = shortTermScore;
            this.longTermScore = longTermScore;
            this.positiveWeight = positiveWeight;
            this.negativeWeight = negativeWeight;
            this.evidenceCount = evidenceCount;
            this.playSignals = playSignals;
            this.completionSignals = completionSignals;
            this.likeSignals = likeSignals;
            this.dislikeSignals = dislikeSignals;
            this.saveSignals = saveSignals;
            this.skipSignals = skipSignals;
            this.replaySignals = replaySignals;
            this.searchSignals = searchSignals;
            this.confidence = confidence;
            this.affinityScore = affinityScore;
            this.lastSignalAt = lastSignalAt;
            this.lastDecayedAt = lastDecayedAt;
            this.explanationJson = explanationJson;
        }

        public boolean isRecentDominant() {
            return Math.abs(shortTermScore) >= Math.abs(longTermScore);
        }
    }

    public static final class ProfileSummary {
        @NonNull public final String accountKey;
        public final long generatedAtMs;
        public final int totalEventsLearned;
        public final int trackCount;
        public final int artistCount;
        public final int albumCount;
        public final int styleCount;
        @NonNull public final List<TastePreference> topTracks;
        @NonNull public final List<TastePreference> topArtists;
        @NonNull public final List<TastePreference> topAlbums;
        @NonNull public final List<TastePreference> topStyles;
        @NonNull public final List<TastePreference> negativePreferences;

        public ProfileSummary(
                @NonNull String accountKey,
                long generatedAtMs,
                int totalEventsLearned,
                int trackCount,
                int artistCount,
                int albumCount,
                int styleCount,
                @NonNull List<TastePreference> topTracks,
                @NonNull List<TastePreference> topArtists,
                @NonNull List<TastePreference> topAlbums,
                @NonNull List<TastePreference> topStyles,
                @NonNull List<TastePreference> negativePreferences) {
            this.accountKey = accountKey;
            this.generatedAtMs = generatedAtMs;
            this.totalEventsLearned = totalEventsLearned;
            this.trackCount = trackCount;
            this.artistCount = artistCount;
            this.albumCount = albumCount;
            this.styleCount = styleCount;
            this.topTracks = Collections.unmodifiableList(topTracks);
            this.topArtists = Collections.unmodifiableList(topArtists);
            this.topAlbums = Collections.unmodifiableList(topAlbums);
            this.topStyles = Collections.unmodifiableList(topStyles);
            this.negativePreferences = Collections.unmodifiableList(negativePreferences);
        }
    }
}
