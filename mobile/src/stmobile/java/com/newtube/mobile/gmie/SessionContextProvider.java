package com.newtube.mobile.gmie;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.UserTasteModel.EntityRef;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds an account-scoped {@link SessionContext} from recent {@code music_events}
 * (last 60 minutes) with:
 * <ul>
 *   <li>Per-{@code (session_id, track_id)} cumulative listening aggregation (no progress-heartbeat inflation),</li>
 *   <li>Isolated {@link SearchIntentJourney} tracking via {@code journey_id} in {@code event_metadata},</li>
 *   <li>Recency-ordered artist/track/style signals for interest-pivot detection.</li>
 * </ul>
 */
public final class SessionContextProvider {
    public static final long SESSION_WINDOW_MS = 60L * 60L * 1000L;
    public static final long SEARCH_INTENT_TTL_MS = 30L * 60L * 1000L;
    private static final long MIN_MEANINGFUL_LISTEN_MS = 20_000L;
    private static final double MIN_MEANINGFUL_RATIO = 0.35d;
    private static final int MAX_SESSION_EVENTS = 60;

    private SessionContextProvider() {
    }

    public static final class SearchIntentJourney {
        @NonNull public final String journeyId;
        @NonNull public final String query;
        @Nullable public final String selectedTrackId;
        @Nullable public final String selectedArtistId;
        @Nullable public final String selectedArtistName;
        public final boolean meaningfulPlay;
        public final boolean completedOrLiked;
        public final long lastActiveAtMs;

        public SearchIntentJourney(
                @NonNull String journeyId,
                @NonNull String query,
                @Nullable String selectedTrackId,
                @Nullable String selectedArtistId,
                @Nullable String selectedArtistName,
                boolean meaningfulPlay,
                boolean completedOrLiked,
                long lastActiveAtMs) {
            this.journeyId = journeyId;
            this.query = query;
            this.selectedTrackId = selectedTrackId;
            this.selectedArtistId = selectedArtistId;
            this.selectedArtistName = selectedArtistName;
            this.meaningfulPlay = meaningfulPlay;
            this.completedOrLiked = completedOrLiked;
            this.lastActiveAtMs = lastActiveAtMs;
        }
    }

    public static final class SessionContext {
        @NonNull public final Set<String> recentTrackIds;
        @NonNull public final Set<String> recentArtistIds;
        @NonNull public final Set<String> recentStyleIds;
        @NonNull public final List<String> orderedPositiveTrackIds;
        @NonNull public final List<String> orderedArtistIds;
        @NonNull public final Map<String, String> recentArtistNames;
        @NonNull public final Map<String, Set<String>> positiveTracksByArtist;
        @NonNull public final Map<String, Set<String>> positiveTracksByStyle;
        @NonNull public final Map<String, String> styleDisplayNames;
        @NonNull public final List<SearchIntentJourney> searchJourneys;
        @NonNull public final List<String> recentSearchQueries;

        public SessionContext(
                @NonNull Set<String> recentTrackIds,
                @NonNull Set<String> recentArtistIds,
                @NonNull Set<String> recentStyleIds) {
            this(recentTrackIds, recentArtistIds, recentStyleIds,
                    new ArrayList<>(recentTrackIds), new ArrayList<>(recentArtistIds),
                    Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                    Collections.emptyMap(), Collections.emptyList(), Collections.emptyList());
        }

        public SessionContext(
                @NonNull Set<String> recentTrackIds,
                @NonNull Set<String> recentArtistIds,
                @NonNull Set<String> recentStyleIds,
                @NonNull List<String> orderedPositiveTrackIds,
                @NonNull List<String> orderedArtistIds,
                @NonNull Map<String, String> recentArtistNames,
                @NonNull Map<String, Set<String>> positiveTracksByArtist,
                @NonNull Map<String, Set<String>> positiveTracksByStyle,
                @NonNull Map<String, String> styleDisplayNames,
                @NonNull List<SearchIntentJourney> searchJourneys,
                @NonNull List<String> recentSearchQueries) {
            this.recentTrackIds = Collections.unmodifiableSet(recentTrackIds);
            this.recentArtistIds = Collections.unmodifiableSet(recentArtistIds);
            this.recentStyleIds = Collections.unmodifiableSet(recentStyleIds);
            this.orderedPositiveTrackIds = Collections.unmodifiableList(orderedPositiveTrackIds);
            this.orderedArtistIds = Collections.unmodifiableList(orderedArtistIds);
            this.recentArtistNames = Collections.unmodifiableMap(recentArtistNames);
            this.positiveTracksByArtist = Collections.unmodifiableMap(positiveTracksByArtist);
            this.positiveTracksByStyle = Collections.unmodifiableMap(positiveTracksByStyle);
            this.styleDisplayNames = Collections.unmodifiableMap(styleDisplayNames);
            this.searchJourneys = Collections.unmodifiableList(searchJourneys);
            this.recentSearchQueries = Collections.unmodifiableList(recentSearchQueries);
        }

        public boolean isEmpty() {
            return recentTrackIds.isEmpty() && recentArtistIds.isEmpty()
                    && recentStyleIds.isEmpty() && recentSearchQueries.isEmpty();
        }

        /** Recency multiplier (1.0 -> 0.75 -> 0.55 -> 0.35) for ordered session artists. */
        public double artistRecencyWeight(@Nullable String artistKey) {
            if (artistKey == null) return 0.0;
            int idx = orderedArtistIds.indexOf(artistKey);
            if (idx < 0) return 0.0;
            if (idx == 0) return 1.00;
            if (idx == 1) return 0.75;
            if (idx == 2) return 0.55;
            return 0.35;
        }
    }

    private static final class PlaybackAgg {
        final String trackId;
        @Nullable final String artistKey;
        @Nullable final String artistName;
        @Nullable final String title;
        @Nullable final String album;
        @Nullable final String journeyId;
        long sumDeltaMs;
        long maxSessionTotalMs;
        long durationMs;
        boolean completed;
        boolean likedOrSaved;
        boolean replayed;
        boolean skipped;
        long lastTs;

        PlaybackAgg(String trackId, String artistKey, String artistName, String title, String album, String journeyId) {
            this.trackId = trackId;
            this.artistKey = artistKey;
            this.artistName = artistName;
            this.title = title;
            this.album = album;
            this.journeyId = journeyId;
        }

        boolean isMeaningfullyPositive() {
            if (skipped && !completed && !likedOrSaved) return false;
            if (completed || likedOrSaved || replayed) return true;
            long cumulativeMs = Math.max(sumDeltaMs, maxSessionTotalMs);
            if (durationMs > 0L) {
                cumulativeMs = Math.min(cumulativeMs, durationMs);
                if ((double) cumulativeMs / (double) durationMs >= MIN_MEANINGFUL_RATIO) {
                    return true;
                }
            }
            return cumulativeMs >= MIN_MEANINGFUL_LISTEN_MS;
        }
    }

    private static final class JourneyBuilder {
        final String journeyId;
        String query;
        String selectedTrackId;
        String selectedArtistId;
        String selectedArtistName;
        boolean meaningfulPlay;
        boolean completedOrLiked;
        long lastActiveAtMs;

        JourneyBuilder(String journeyId, String query, long ts) {
            this.journeyId = journeyId;
            this.query = query;
            this.lastActiveAtMs = ts;
        }
    }

    @NonNull
    public static SessionContext getSessionContext(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            long nowMs) {
        return getSessionContext(db, Collections.singletonList(accountKey), nowMs);
    }

    @NonNull
    public static SessionContext getSessionContext(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys,
            long nowMs) {
        if (accountKeys.isEmpty()) {
            return new SessionContext(Collections.emptySet(), Collections.emptySet(), Collections.emptySet());
        }
        Set<String> trackIds = new LinkedHashSet<>();
        Set<String> artistIds = new LinkedHashSet<>();
        Set<String> styleIds = new LinkedHashSet<>();
        List<String> orderedPositiveTracks = new ArrayList<>();
        List<String> orderedArtists = new ArrayList<>();
        Map<String, String> artistNames = new LinkedHashMap<>();
        Map<String, Set<String>> posByArtist = new LinkedHashMap<>();
        Map<String, Set<String>> posByStyle = new LinkedHashMap<>();
        Map<String, String> styleNames = new LinkedHashMap<>();

        Map<String, PlaybackAgg> aggBySessionTrack = new LinkedHashMap<>();
        Map<String, JourneyBuilder> journeys = new LinkedHashMap<>();
        List<String> searchQueries = new ArrayList<>();
        Set<String> seenQueries = new HashSet<>();

        long cutoff = Math.max(0L, nowMs - SESSION_WINDOW_MS);

        String[] baseArgs = new String[]{
                String.valueOf(cutoff),
                EventType.TRACK_PLAY_STARTED,
                EventType.LISTENING_PROGRESS,
                EventType.TRACK_COMPLETED,
                EventType.TRACK_LIKED,
                EventType.TRACK_SAVED,
                EventType.TRACK_REPLAYED,
                EventType.TRACK_SKIPPED,
                EventType.SEARCH_SUBMITTED,
                EventType.SEARCH_RESULT_SELECTED
        };
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_MUSIC_EVENTS,
                new String[]{"event_type", "track_id", "title", "artist_id", "artist_name",
                        "album_name", "search_query", "session_id", "event_timestamp", "event_metadata"},
                TasteProfileRepository.buildAccountInClause(accountKeys)
                        + " AND event_timestamp >= ? AND event_type IN (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                TasteProfileRepository.appendAccountArgs(accountKeys, baseArgs),
                null, null,
                "event_timestamp DESC",
                String.valueOf(MAX_SESSION_EVENTS))) {
            while (c.moveToNext()) {
                String type = c.getString(0);
                String trackId = GmieModels.emptyToNull(c.getString(1));
                String title = GmieModels.emptyToNull(c.getString(2));
                String artistIdRaw = GmieModels.emptyToNull(c.getString(3));
                String artistName = GmieModels.emptyToNull(c.getString(4));
                String album = GmieModels.emptyToNull(c.getString(5));
                String query = GmieModels.emptyToNull(c.getString(6));
                String sessionId = GmieModels.emptyToNull(c.getString(7));
                long ts = c.getLong(8);
                JSONObject meta = TasteFeatureExtractor.parseMeta(c.getString(9));
                String journeyId = meta != null ? GmieModels.emptyToNull(meta.optString("journey_id", null)) : null;

                if (EventType.SEARCH_SUBMITTED.equals(type) || EventType.SEARCH_RESULT_SELECTED.equals(type)) {
                    if (query != null && (nowMs - ts) <= SEARCH_INTENT_TTL_MS
                            && seenQueries.add(query.trim().toLowerCase())) {
                        searchQueries.add(query.trim());
                    }
                    if (journeyId != null) {
                        JourneyBuilder jb = journeys.computeIfAbsent(journeyId,
                                k -> new JourneyBuilder(k, query != null ? query : "", ts));
                        if (jb.query.isEmpty() && query != null) jb.query = query;
                        jb.lastActiveAtMs = Math.max(jb.lastActiveAtMs, ts);
                        if (EventType.SEARCH_RESULT_SELECTED.equals(type)) {
                            if (jb.selectedTrackId == null && trackId != null) jb.selectedTrackId = trackId;
                            String aKey = TasteFeatureExtractor.resolveArtistId(artistIdRaw, artistName);
                            if (jb.selectedArtistId == null && aKey != null) jb.selectedArtistId = aKey;
                            if (jb.selectedArtistName == null && artistName != null) jb.selectedArtistName = artistName;
                        }
                    }
                    continue;
                }

                String artistKey = TasteFeatureExtractor.resolveArtistId(artistIdRaw, artistName);
                if (trackId != null) trackIds.add(trackId);
                if (artistKey != null) {
                    artistIds.add(artistKey);
                    if (artistName != null && !artistNames.containsKey(artistKey)) {
                        artistNames.put(artistKey, artistName);
                    }
                    if (!orderedArtists.contains(artistKey)) {
                        orderedArtists.add(artistKey);
                    }
                }
                for (EntityRef ref : TasteFeatureExtractor.extractStyleRefs(title, album, null)) {
                    if (EntityType.STYLE.equals(ref.entityType)) {
                        styleIds.add(ref.entityId);
                        if (ref.displayName != null) styleNames.putIfAbsent(ref.entityId, ref.displayName);
                    }
                }

                if (trackId == null) continue;
                String aggKey = (sessionId != null ? sessionId : "no_sess") + "::" + trackId;
                PlaybackAgg agg = aggBySessionTrack.computeIfAbsent(aggKey,
                        k -> new PlaybackAgg(trackId, artistKey, artistName, title, album, journeyId));
                agg.lastTs = Math.max(agg.lastTs, ts);

                if (meta != null) {
                    long dur = meta.optLong("duration_ms", 0L);
                    if (dur > 0L) agg.durationMs = Math.max(agg.durationMs, dur);
                    if (EventType.LISTENING_PROGRESS.equals(type)) {
                        agg.sumDeltaMs += Math.max(0L, meta.optLong("listen_delta_ms", 0L));
                        agg.maxSessionTotalMs = Math.max(agg.maxSessionTotalMs,
                                Math.max(0L, meta.optLong("total_session_listen_ms", 0L)));
                    }
                }
                if (EventType.TRACK_COMPLETED.equals(type)) agg.completed = true;
                else if (EventType.TRACK_LIKED.equals(type) || EventType.TRACK_SAVED.equals(type)) agg.likedOrSaved = true;
                else if (EventType.TRACK_REPLAYED.equals(type)) agg.replayed = true;
                else if (EventType.TRACK_SKIPPED.equals(type)) agg.skipped = true;
            }
        } catch (Throwable ignored) {
        }

        // Convert aggregated (session_id, track_id) sessions into distinct positive track sets.
        for (PlaybackAgg agg : aggBySessionTrack.values()) {
            if (!agg.isMeaningfullyPositive()) continue;
            if (!orderedPositiveTracks.contains(agg.trackId)) {
                orderedPositiveTracks.add(agg.trackId);
            }
            if (agg.artistKey != null) {
                posByArtist.computeIfAbsent(agg.artistKey, k -> new LinkedHashSet<>()).add(agg.trackId);
            }
            for (EntityRef ref : TasteFeatureExtractor.extractStyleRefs(agg.title, agg.album, null)) {
                if (EntityType.STYLE.equals(ref.entityType)) {
                    posByStyle.computeIfAbsent(ref.entityId, k -> new LinkedHashSet<>()).add(agg.trackId);
                }
            }
            if (agg.journeyId != null) {
                JourneyBuilder jb = journeys.get(agg.journeyId);
                if (jb != null) {
                    jb.meaningfulPlay = true;
                    if (agg.completed || agg.likedOrSaved) jb.completedOrLiked = true;
                    jb.lastActiveAtMs = Math.max(jb.lastActiveAtMs, agg.lastTs);
                }
            }
        }

        List<SearchIntentJourney> journeyList = new ArrayList<>(journeys.size());
        for (JourneyBuilder jb : journeys.values()) {
            if (jb.query.isEmpty()) continue;
            journeyList.add(new SearchIntentJourney(
                    jb.journeyId, jb.query, jb.selectedTrackId, jb.selectedArtistId,
                    jb.selectedArtistName, jb.meaningfulPlay, jb.completedOrLiked, jb.lastActiveAtMs));
        }

        return new SessionContext(
                trackIds, artistIds, styleIds,
                orderedPositiveTracks, orderedArtists, artistNames,
                posByArtist, posByStyle, styleNames,
                journeyList, searchQueries);
    }
}
