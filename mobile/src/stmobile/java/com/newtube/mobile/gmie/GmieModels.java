package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Immutable data models and constants for GuTube Music Intelligence Engine (GMIE) Phase 1.
 * All types are plain Java DTOs with no UI or external ML dependencies.
 */
public final class GmieModels {
    private GmieModels() {
    }

    public static final String GUEST_ACCOUNT_KEY = "guest";

    public static final class EventType {
        public static final String SEARCH_SUBMITTED = "SEARCH_SUBMITTED";
        public static final String SEARCH_RESULT_SELECTED = "SEARCH_RESULT_SELECTED";
        public static final String TRACK_PLAY_STARTED = "TRACK_PLAY_STARTED";
        public static final String LISTENING_PROGRESS = "LISTENING_PROGRESS";
        public static final String TRACK_COMPLETED = "TRACK_COMPLETED";
        public static final String TRACK_SKIPPED = "TRACK_SKIPPED";
        public static final String TRACK_REPLAYED = "TRACK_REPLAYED";
        public static final String TRACK_LIKED = "TRACK_LIKED";
        public static final String TRACK_DISLIKED = "TRACK_DISLIKED";
        public static final String TRACK_SAVED = "TRACK_SAVED";
        public static final String ARTIST_OPENED = "ARTIST_OPENED";
        public static final String ALBUM_OPENED = "ALBUM_OPENED";
        public static final String PLAYLIST_OPENED = "PLAYLIST_OPENED";

        private EventType() {
        }
    }

    public static final class Source {
        public static final String HOME = "HOME";
        public static final String SEARCH = "SEARCH";
        public static final String EXPLORE = "EXPLORE";
        public static final String LIBRARY = "LIBRARY";
        public static final String PLAYLIST = "PLAYLIST";
        public static final String ALBUM = "ALBUM";
        public static final String ARTIST = "ARTIST";
        public static final String MOOD = "MOOD";
        public static final String HISTORY = "HISTORY";
        public static final String DOWNLOADS = "DOWNLOADS";
        public static final String CACHED = "CACHED";
        public static final String RADIO = "RADIO";
        public static final String AUTOPLAY = "AUTOPLAY";
        public static final String QUEUE = "QUEUE";
        public static final String PLAYER = "PLAYER";
        public static final String MINI_PLAYER = "MINI_PLAYER";
        public static final String CAR_AUTO = "CAR_AUTO";
        public static final String EXTERNAL = "EXTERNAL";
        public static final String LEGACY_MIGRATION = "LEGACY_MIGRATION";
        public static final String UNKNOWN = "UNKNOWN";

        private Source() {
        }
    }

    public static final class TrackSnapshot {
        @Nullable public final String trackId;
        @Nullable public final String title;
        @Nullable public final String artistId;
        @Nullable public final String artistName;
        @Nullable public final String albumId;
        @Nullable public final String albumName;
        public final long durationMs;
        @Nullable public final String musicVideoType;
        @Nullable public final String artUrl;

        public TrackSnapshot(
                @Nullable String trackId,
                @Nullable String title,
                @Nullable String artistId,
                @Nullable String artistName,
                @Nullable String albumId,
                @Nullable String albumName,
                long durationMs,
                @Nullable String musicVideoType,
                @Nullable String artUrl) {
            this.trackId = emptyToNull(trackId);
            this.title = emptyToNull(title);
            this.artistId = emptyToNull(artistId);
            this.artistName = emptyToNull(artistName);
            this.albumId = emptyToNull(albumId);
            this.albumName = emptyToNull(albumName);
            this.durationMs = Math.max(0L, durationMs);
            this.musicVideoType = emptyToNull(musicVideoType);
            this.artUrl = emptyToNull(artUrl);
        }
    }

    public static final class ProvenanceInfo {
        @NonNull public final String source;
        @Nullable public final String searchQuery;
        @Nullable public final String detailId;
        @Nullable public final String searchJourneyId;
        public final long recordedAtMs;

        public ProvenanceInfo(
                @NonNull String source,
                @Nullable String searchQuery,
                @Nullable String detailId,
                long recordedAtMs) {
            this(source, searchQuery, detailId, null, recordedAtMs);
        }

        public ProvenanceInfo(
                @NonNull String source,
                @Nullable String searchQuery,
                @Nullable String detailId,
                @Nullable String searchJourneyId,
                long recordedAtMs) {
            this.source = source;
            this.searchQuery = emptyToNull(searchQuery);
            this.detailId = emptyToNull(detailId);
            this.searchJourneyId = emptyToNull(searchJourneyId);
            this.recordedAtMs = recordedAtMs;
        }
    }

    public static final class MusicEvent {
        @NonNull public final String eventId;
        @NonNull public final String eventType;
        @Nullable public final String trackId;
        @Nullable public final String title;
        @Nullable public final String artistId;
        @Nullable public final String artistName;
        @Nullable public final String albumId;
        @Nullable public final String albumName;
        @Nullable public final String searchQuery;
        @NonNull public final String source;
        @NonNull public final String sessionId;
        @NonNull public final String accountKey;
        public final long eventTimestamp;
        @Nullable public final String eventMetadata;

        public MusicEvent(
                @NonNull String eventId,
                @NonNull String eventType,
                @Nullable String trackId,
                @Nullable String title,
                @Nullable String artistId,
                @Nullable String artistName,
                @Nullable String albumId,
                @Nullable String albumName,
                @Nullable String searchQuery,
                @NonNull String source,
                @NonNull String sessionId,
                @NonNull String accountKey,
                long eventTimestamp,
                @Nullable String eventMetadata) {
            this.eventId = eventId;
            this.eventType = eventType;
            this.trackId = emptyToNull(trackId);
            this.title = emptyToNull(title);
            this.artistId = emptyToNull(artistId);
            this.artistName = emptyToNull(artistName);
            this.albumId = emptyToNull(albumId);
            this.albumName = emptyToNull(albumName);
            this.searchQuery = emptyToNull(searchQuery);
            this.source = source;
            this.sessionId = sessionId;
            this.accountKey = accountKey;
            this.eventTimestamp = eventTimestamp;
            this.eventMetadata = emptyToNull(eventMetadata);
        }
    }

    public static final class TrackInteraction {
        @NonNull public final String accountKey;
        @NonNull public final String trackId;
        @Nullable public final String title;
        @Nullable public final String artistId;
        @Nullable public final String artistName;
        @Nullable public final String albumId;
        @Nullable public final String albumName;
        public final long durationMs;
        @Nullable public final String musicVideoType;
        @Nullable public final String artUrl;
        public final int playCount;
        public final int qualifiedPlayCount;
        public final int completionCount;
        public final int skipCount;
        public final int likeCount;
        public final int dislikeCount;
        public final int saveCount;
        public final int replayCount;
        public final long totalListeningMs;
        public final long lastInteractionTimestamp;

        public TrackInteraction(
                @NonNull String accountKey,
                @NonNull String trackId,
                @Nullable String title,
                @Nullable String artistId,
                @Nullable String artistName,
                @Nullable String albumId,
                @Nullable String albumName,
                long durationMs,
                @Nullable String musicVideoType,
                @Nullable String artUrl,
                int playCount,
                int qualifiedPlayCount,
                int completionCount,
                int skipCount,
                int likeCount,
                int dislikeCount,
                int saveCount,
                int replayCount,
                long totalListeningMs,
                long lastInteractionTimestamp) {
            this.accountKey = accountKey;
            this.trackId = trackId;
            this.title = title;
            this.artistId = artistId;
            this.artistName = artistName;
            this.albumId = albumId;
            this.albumName = albumName;
            this.durationMs = durationMs;
            this.musicVideoType = musicVideoType;
            this.artUrl = artUrl;
            this.playCount = playCount;
            this.qualifiedPlayCount = qualifiedPlayCount;
            this.completionCount = completionCount;
            this.skipCount = skipCount;
            this.likeCount = likeCount;
            this.dislikeCount = dislikeCount;
            this.saveCount = saveCount;
            this.replayCount = replayCount;
            this.totalListeningMs = totalListeningMs;
            this.lastInteractionTimestamp = lastInteractionTimestamp;
        }
    }

    @Nullable
    public static String emptyToNull(@Nullable String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
