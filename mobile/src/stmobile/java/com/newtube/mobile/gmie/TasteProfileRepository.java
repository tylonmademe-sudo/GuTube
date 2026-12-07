package com.newtube.mobile.gmie;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.UserTasteModel.EntityRef;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.SignalDelta;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Transactional SQLite repository for GMIE Phase 2 taste entities and idempotent event tracking.
 *
 * <p>All methods expect to be called on the {@code gmie-db} executor (never on the main thread).
 */
public final class TasteProfileRepository {
    private static final int DEFAULT_BATCH_SIZE = 100;

    private TasteProfileRepository() {
    }

    /**
     * Incrementally learns up to {@code maxEvents} unprocessed {@code music_events} inside
     * atomic transactions. Safe to repeat; already-processed events are skipped via
     * {@code taste_processed_events}.
     *
     * @return number of newly learned events.
     */
    public static boolean hasUnprocessedEvents(@NonNull SQLiteDatabase db) {
        String sql = "SELECT 1 FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS + " e "
                + "LEFT JOIN " + GmieDatabaseHelper.TABLE_TASTE_PROCESSED_EVENTS + " p "
                + "ON e.event_id = p.event_id "
                + "WHERE p.event_id IS NULL LIMIT 1";
        try (Cursor c = db.rawQuery(sql, null)) {
            return c.moveToFirst();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int processUnprocessedEvents(@NonNull SQLiteDatabase db, int maxEvents) {
        int remaining = Math.max(1, maxEvents);
        int totalProcessed = 0;

        while (remaining > 0) {
            int batchLimit = Math.min(DEFAULT_BATCH_SIZE, remaining);
            List<MusicEvent> batch = fetchUnprocessedEvents(db, batchLimit);
            if (batch.isEmpty()) {
                break;
            }
            int processedInBatch = learnBatchInTransaction(db, batch);
            totalProcessed += processedInBatch;
            remaining -= batch.size();
            if (batch.size() < batchLimit) {
                break;
            }
        }
        return totalProcessed;
    }

    private static List<MusicEvent> fetchUnprocessedEvents(@NonNull SQLiteDatabase db, int limit) {
        List<MusicEvent> events = new ArrayList<>();
        String sql = "SELECT e.* FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS + " e "
                + "LEFT JOIN " + GmieDatabaseHelper.TABLE_TASTE_PROCESSED_EVENTS + " p "
                + "ON e.event_id = p.event_id "
                + "WHERE p.event_id IS NULL "
                + "ORDER BY e.event_timestamp ASC "
                + "LIMIT ?";
        try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(limit)})) {
            while (c.moveToNext()) {
                events.add(readEvent(c));
            }
        }
        return events;
    }

    private static int learnBatchInTransaction(@NonNull SQLiteDatabase db, @NonNull List<MusicEvent> batch) {
        int learned = 0;
        long nowMs = System.currentTimeMillis();
        db.beginTransactionNonExclusive();
        try {
            for (MusicEvent event : batch) {
                if (!markEventProcessedIfNew(db, event.eventId, event.accountKey, nowMs)) {
                    continue; // Already learned by another run; strict duplicate prevention.
                }
                learnSingleEvent(db, event);
                learned++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return learned;
    }

    private static boolean markEventProcessedIfNew(
            @NonNull SQLiteDatabase db,
            @NonNull String eventId,
            @NonNull String accountKey,
            long processedAtMs) {
        ContentValues cv = new ContentValues();
        cv.put("event_id", eventId);
        cv.put("account_key", accountKey);
        cv.put("processed_at", processedAtMs);
        return db.insertWithOnConflict(
                GmieDatabaseHelper.TABLE_TASTE_PROCESSED_EVENTS,
                null,
                cv,
                SQLiteDatabase.CONFLICT_IGNORE) != -1L;
    }

    private static void learnSingleEvent(@NonNull SQLiteDatabase db, @NonNull MusicEvent event) {
        TrackMetaInfo trackMeta = lookupTrackMeta(db, event.accountKey, event.trackId);
        SignalDelta signal = TasteScoringEngine.evaluateSignal(event, trackMeta.durationMs);
        if (signal.rawWeight == 0.0
                && signal.playDelta == 0
                && signal.completionDelta == 0
                && signal.likeDelta == 0
                && signal.dislikeDelta == 0
                && signal.saveDelta == 0
                && signal.skipDelta == 0
                && signal.replayDelta == 0
                && signal.searchDelta == 0) {
            return;
        }

        JSONObject meta = TasteFeatureExtractor.parseMeta(event.eventMetadata);
        boolean earlySkip = meta != null && meta.optBoolean("early_skip", false);

        List<EntityRef> entities = TasteFeatureExtractor.extractEntities(event, trackMeta.musicVideoType, earlySkip);
        for (EntityRef ref : entities) {
            TastePreference existing = getPreference(db, event.accountKey, ref.entityType, ref.entityId);
            TastePreference updated = TasteScoringEngine.applySignal(
                    existing,
                    event.accountKey,
                    ref.entityType,
                    ref.entityId,
                    ref.displayName,
                    ref.weightMultiplier,
                    signal,
                    event.eventTimestamp);
            upsertPreference(db, updated);

            if (EntityType.ARTIST.equals(ref.entityType)) {
                syncArtistPreferencesTable(db, updated);
            }
        }
    }

    @Nullable
    public static TastePreference getPreference(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            @NonNull String entityType,
            @NonNull String entityId) {
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_TASTE_ENTITIES,
                null,
                "account_key = ? AND entity_type = ? AND entity_id = ?",
                new String[]{accountKey, entityType, entityId},
                null, null, null, "1")) {
            if (c.moveToFirst()) {
                return readPreference(c);
            }
        }
        return null;
    }

    @NonNull
    static String buildAccountInClause(@NonNull List<String> accountKeys) {
        if (accountKeys.size() == 1) {
            return "account_key = ?";
        }
        StringBuilder sb = new StringBuilder("account_key IN (");
        for (int i = 0; i < accountKeys.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append('?');
        }
        sb.append(')');
        return sb.toString();
    }

    @NonNull
    static String[] appendAccountArgs(@NonNull List<String> accountKeys, @NonNull String... tail) {
        String[] args = new String[accountKeys.size() + tail.length];
        for (int i = 0; i < accountKeys.size(); i++) {
            args[i] = accountKeys.get(i);
        }
        System.arraycopy(tail, 0, args, accountKeys.size(), tail.length);
        return args;
    }

    @NonNull
    public static List<TastePreference> getTopPreferences(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            @NonNull String entityType,
            int limit,
            long nowMs) {
        return getTopPreferences(db, Collections.singletonList(accountKey), entityType, limit, nowMs);
    }

    @NonNull
    public static List<TastePreference> getTopPreferences(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys,
            @NonNull String entityType,
            int limit,
            long nowMs) {
        int safeLimit = Math.max(1, limit);
        int fetchLimit = Math.min(300, safeLimit * 3);
        Map<String, TastePreference> merged = new HashMap<>();
        if (accountKeys.isEmpty()) return Collections.emptyList();
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_TASTE_ENTITIES,
                null,
                buildAccountInClause(accountKeys) + " AND entity_type = ? AND affinity_score > 0",
                appendAccountArgs(accountKeys, entityType),
                null, null,
                "affinity_score DESC",
                String.valueOf(fetchLimit))) {
            while (c.moveToNext()) {
                TastePreference decayed = TasteScoringEngine.withTimeDecay(readPreference(c), nowMs);
                if (decayed.affinityScore > 0.0) {
                    TastePreference existing = merged.get(decayed.entityId);
                    if (existing == null || decayed.lastSignalAt > existing.lastSignalAt) {
                        merged.put(decayed.entityId, decayed);
                    }
                }
            }
        }
        List<TastePreference> list = new ArrayList<>(merged.values());
        list.sort((a, b) -> Double.compare(b.affinityScore, a.affinityScore));
        if (list.size() > safeLimit) {
            return new ArrayList<>(list.subList(0, safeLimit));
        }
        return list;
    }

    @NonNull
    public static List<TastePreference> getNegativePreferences(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            int limit,
            long nowMs) {
        return getNegativePreferences(db, Collections.singletonList(accountKey), limit, nowMs);
    }

    @NonNull
    public static List<TastePreference> getNegativePreferences(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys,
            int limit,
            long nowMs) {
        int safeLimit = Math.max(1, limit);
        int fetchLimit = Math.min(300, safeLimit * 3);
        Map<String, TastePreference> merged = new HashMap<>();
        if (accountKeys.isEmpty()) return Collections.emptyList();
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_TASTE_ENTITIES,
                null,
                buildAccountInClause(accountKeys) + " AND affinity_score < 0",
                appendAccountArgs(accountKeys),
                null, null,
                "affinity_score ASC",
                String.valueOf(fetchLimit))) {
            while (c.moveToNext()) {
                TastePreference decayed = TasteScoringEngine.withTimeDecay(readPreference(c), nowMs);
                if (decayed.affinityScore < 0.0) {
                    String key = decayed.entityType + ":" + decayed.entityId;
                    TastePreference existing = merged.get(key);
                    if (existing == null || decayed.lastSignalAt > existing.lastSignalAt) {
                        merged.put(key, decayed);
                    }
                }
            }
        }
        List<TastePreference> list = new ArrayList<>(merged.values());
        list.sort((a, b) -> Double.compare(a.affinityScore, b.affinityScore));
        if (list.size() > safeLimit) {
            return new ArrayList<>(list.subList(0, safeLimit));
        }
        return list;
    }

    @NonNull
    public static ProfileSummary getProfileSummary(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            int topLimit,
            long nowMs) {
        return getProfileSummary(db, Collections.singletonList(accountKey), topLimit, nowMs);
    }

    @NonNull
    public static ProfileSummary getProfileSummary(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys,
            int topLimit,
            long nowMs) {
        String primaryKey = accountKeys.isEmpty() ? GmieModels.GUEST_ACCOUNT_KEY : accountKeys.get(0);
        int learnedCount = countProcessedEvents(db, primaryKey);
        int trackCount = countEntities(db, primaryKey, EntityType.TRACK);
        int artistCount = countEntities(db, primaryKey, EntityType.ARTIST);
        int albumCount = countEntities(db, primaryKey, EntityType.ALBUM);
        int styleCount = countEntities(db, primaryKey, EntityType.STYLE);

        List<TastePreference> topTracks = getTopPreferences(db, accountKeys, EntityType.TRACK, topLimit, nowMs);
        List<TastePreference> topArtists = getTopPreferences(db, accountKeys, EntityType.ARTIST, topLimit, nowMs);
        List<TastePreference> topAlbums = getTopPreferences(db, accountKeys, EntityType.ALBUM, topLimit, nowMs);
        List<TastePreference> topStyles = getTopPreferences(db, accountKeys, EntityType.STYLE, topLimit, nowMs);
        List<TastePreference> negatives = getNegativePreferences(db, accountKeys, topLimit, nowMs);

        return new ProfileSummary(
                primaryKey,
                nowMs,
                learnedCount,
                trackCount,
                artistCount,
                albumCount,
                styleCount,
                topTracks,
                topArtists,
                topAlbums,
                topStyles,
                negatives);
    }

    @NonNull
    public static Map<String, TastePreference> getAllPreferencesMap(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            long nowMs) {
        return getAllPreferencesMap(db, Collections.singletonList(accountKey), nowMs);
    }

    @NonNull
    public static Map<String, TastePreference> getAllPreferencesMap(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys,
            long nowMs) {
        Map<String, TastePreference> map = new HashMap<>();
        if (accountKeys.isEmpty()) return map;
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_TASTE_ENTITIES,
                null,
                buildAccountInClause(accountKeys),
                appendAccountArgs(accountKeys),
                null, null, null)) {
            while (c.moveToNext()) {
                TastePreference pref = TasteScoringEngine.withTimeDecay(readPreference(c), nowMs);
                String k = pref.entityType + ":" + pref.entityId;
                TastePreference existing = map.get(k);
                if (existing == null || pref.lastSignalAt > existing.lastSignalAt) {
                    map.put(k, pref);
                }
            }
        }
        return map;
    }

    @NonNull
    public static Map<String, GmieModels.TrackInteraction> getTrackInteractionsMap(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey) {
        return getTrackInteractionsMap(db, Collections.singletonList(accountKey));
    }

    @NonNull
    public static Map<String, GmieModels.TrackInteraction> getTrackInteractionsMap(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys) {
        Map<String, GmieModels.TrackInteraction> map = new HashMap<>();
        if (accountKeys.isEmpty()) return map;
        String primaryKey = accountKeys.get(0);
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS,
                null,
                buildAccountInClause(accountKeys),
                appendAccountArgs(accountKeys),
                null, null, null)) {
            while (c.moveToNext()) {
                String trackId = c.getString(c.getColumnIndexOrThrow("track_id"));
                long ts = c.getLong(c.getColumnIndexOrThrow("last_interaction_timestamp"));
                GmieModels.TrackInteraction existing = map.get(trackId);
                if (existing != null && existing.lastInteractionTimestamp > ts) {
                    continue;
                }
                map.put(trackId, new GmieModels.TrackInteraction(
                        primaryKey,
                        trackId,
                        c.getString(c.getColumnIndexOrThrow("title")),
                        c.getString(c.getColumnIndexOrThrow("artist_id")),
                        c.getString(c.getColumnIndexOrThrow("artist_name")),
                        c.getString(c.getColumnIndexOrThrow("album_id")),
                        c.getString(c.getColumnIndexOrThrow("album_name")),
                        c.getLong(c.getColumnIndexOrThrow("duration_ms")),
                        c.getString(c.getColumnIndexOrThrow("music_video_type")),
                        c.getString(c.getColumnIndexOrThrow("art_url")),
                        c.getInt(c.getColumnIndexOrThrow("play_count")),
                        c.getInt(c.getColumnIndexOrThrow("qualified_play_count")),
                        c.getInt(c.getColumnIndexOrThrow("completion_count")),
                        c.getInt(c.getColumnIndexOrThrow("skip_count")),
                        c.getInt(c.getColumnIndexOrThrow("like_count")),
                        c.getInt(c.getColumnIndexOrThrow("dislike_count")),
                        c.getInt(c.getColumnIndexOrThrow("save_count")),
                        c.getInt(c.getColumnIndexOrThrow("replay_count")),
                        c.getLong(c.getColumnIndexOrThrow("total_listening_ms")),
                        c.getLong(c.getColumnIndexOrThrow("last_interaction_timestamp"))));
            }
        }
        return map;
    }

    private static int countProcessedEvents(@NonNull SQLiteDatabase db, @NonNull String accountKey) {
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_TASTE_PROCESSED_EVENTS + " WHERE account_key = ?",
                new String[]{accountKey})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private static int countEntities(@NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull String entityType) {
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_TASTE_ENTITIES
                        + " WHERE account_key = ? AND entity_type = ?",
                new String[]{accountKey, entityType})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private static void upsertPreference(@NonNull SQLiteDatabase db, @NonNull TastePreference p) {
        ContentValues cv = new ContentValues();
        cv.put("account_key", p.accountKey);
        cv.put("entity_type", p.entityType);
        cv.put("entity_id", p.entityId);
        cv.put("display_name", p.displayName);
        cv.put("short_term_score", p.shortTermScore);
        cv.put("long_term_score", p.longTermScore);
        cv.put("positive_weight", p.positiveWeight);
        cv.put("negative_weight", p.negativeWeight);
        cv.put("evidence_count", p.evidenceCount);
        cv.put("play_signals", p.playSignals);
        cv.put("completion_signals", p.completionSignals);
        cv.put("like_signals", p.likeSignals);
        cv.put("dislike_signals", p.dislikeSignals);
        cv.put("save_signals", p.saveSignals);
        cv.put("skip_signals", p.skipSignals);
        cv.put("replay_signals", p.replaySignals);
        cv.put("search_signals", p.searchSignals);
        cv.put("confidence", p.confidence);
        cv.put("affinity_score", p.affinityScore);
        cv.put("last_signal_at", p.lastSignalAt);
        cv.put("last_decayed_at", p.lastDecayedAt);
        cv.put("explanation_json", p.explanationJson);
        db.insertWithOnConflict(GmieDatabaseHelper.TABLE_TASTE_ENTITIES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static void syncArtistPreferencesTable(@NonNull SQLiteDatabase db, @NonNull TastePreference artistPref) {
        ContentValues cv = new ContentValues();
        cv.put("account_key", artistPref.accountKey);
        cv.put("artist_id", artistPref.entityId);
        cv.put("artist_name", artistPref.displayName);
        cv.put("play_count", Math.max(0, artistPref.playSignals));
        cv.put("skip_count", Math.max(0, artistPref.skipSignals));
        cv.put("like_count", Math.max(0, artistPref.likeSignals));
        cv.put("dislike_count", Math.max(0, artistPref.dislikeSignals));
        cv.put("affinity_score", artistPref.affinityScore);
        cv.put("last_interaction_timestamp", artistPref.lastSignalAt);
        db.insertWithOnConflict(GmieDatabaseHelper.TABLE_ARTIST_PREFERENCES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @NonNull
    private static TrackMetaInfo lookupTrackMeta(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            @Nullable String trackId) {
        if (trackId == null) {
            return TrackMetaInfo.EMPTY;
        }
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS,
                new String[]{"duration_ms", "music_video_type"},
                "account_key = ? AND track_id = ?",
                new String[]{accountKey, trackId},
                null, null, null, "1")) {
            if (c.moveToFirst()) {
                return new TrackMetaInfo(c.getLong(0), c.getString(1));
            }
        }
        return TrackMetaInfo.EMPTY;
    }

    private static MusicEvent readEvent(@NonNull Cursor c) {
        return new MusicEvent(
                c.getString(c.getColumnIndexOrThrow("event_id")),
                c.getString(c.getColumnIndexOrThrow("event_type")),
                c.getString(c.getColumnIndexOrThrow("track_id")),
                c.getString(c.getColumnIndexOrThrow("title")),
                c.getString(c.getColumnIndexOrThrow("artist_id")),
                c.getString(c.getColumnIndexOrThrow("artist_name")),
                c.getString(c.getColumnIndexOrThrow("album_id")),
                c.getString(c.getColumnIndexOrThrow("album_name")),
                c.getString(c.getColumnIndexOrThrow("search_query")),
                c.getString(c.getColumnIndexOrThrow("source")),
                c.getString(c.getColumnIndexOrThrow("session_id")),
                c.getString(c.getColumnIndexOrThrow("account_key")),
                c.getLong(c.getColumnIndexOrThrow("event_timestamp")),
                c.getString(c.getColumnIndexOrThrow("event_metadata")));
    }

    private static TastePreference readPreference(@NonNull Cursor c) {
        return new TastePreference(
                c.getString(c.getColumnIndexOrThrow("account_key")),
                c.getString(c.getColumnIndexOrThrow("entity_type")),
                c.getString(c.getColumnIndexOrThrow("entity_id")),
                c.getString(c.getColumnIndexOrThrow("display_name")),
                c.getDouble(c.getColumnIndexOrThrow("short_term_score")),
                c.getDouble(c.getColumnIndexOrThrow("long_term_score")),
                c.getDouble(c.getColumnIndexOrThrow("positive_weight")),
                c.getDouble(c.getColumnIndexOrThrow("negative_weight")),
                c.getInt(c.getColumnIndexOrThrow("evidence_count")),
                c.getInt(c.getColumnIndexOrThrow("play_signals")),
                c.getInt(c.getColumnIndexOrThrow("completion_signals")),
                c.getInt(c.getColumnIndexOrThrow("like_signals")),
                c.getInt(c.getColumnIndexOrThrow("dislike_signals")),
                c.getInt(c.getColumnIndexOrThrow("save_signals")),
                c.getInt(c.getColumnIndexOrThrow("skip_signals")),
                c.getInt(c.getColumnIndexOrThrow("replay_signals")),
                c.getInt(c.getColumnIndexOrThrow("search_signals")),
                c.getDouble(c.getColumnIndexOrThrow("confidence")),
                c.getDouble(c.getColumnIndexOrThrow("affinity_score")),
                c.getLong(c.getColumnIndexOrThrow("last_signal_at")),
                c.getLong(c.getColumnIndexOrThrow("last_decayed_at")),
                c.getString(c.getColumnIndexOrThrow("explanation_json")));
    }

    private static final class TrackMetaInfo {
        static final TrackMetaInfo EMPTY = new TrackMetaInfo(0L, null);
        final long durationMs;
        @Nullable final String musicVideoType;

        TrackMetaInfo(long durationMs, @Nullable String musicVideoType) {
            this.durationMs = durationMs;
            this.musicVideoType = musicVideoType;
        }
    }
}
