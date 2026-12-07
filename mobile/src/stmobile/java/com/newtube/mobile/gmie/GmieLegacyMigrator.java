package com.newtube.mobile.gmie;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Non-destructive, idempotent, asynchronous one-time seed migration from legacy MeeTune
 * {@code SharedPreferences} stores into {@code meetune_gmie.db}.
 *
 * <p>Never modifies or deletes any existing {@code SharedPreferences} key. Uses {@code "guest"}
 * profile when legacy device-local entries carry no reliable account attribution.
 */
public final class GmieLegacyMigrator {
    private static final String TAG = "GMIE_Migrator";
    private static final String MIGRATIONS_PREFS = "newtube_migrations";
    private static final String KEY_MIGRATED_V1 = "gmie_phase1_migrated_v1";
    private static final String KEY_MIGRATED_V2 = "gmie_phase1_migrated_v2";
    private static final String LEGACY_SESSION_ID = "legacy_migration_v2";
    private static final Pattern DURATION_PATTERN = Pattern.compile("(\\d+):(\\d{2})(?::(\\d{2}))?");

    private GmieLegacyMigrator() {
    }

    public static void migrateAsync(@NonNull Context context) {
        final Context app = context.getApplicationContext();
        SharedPreferences migrations = app.getSharedPreferences(MIGRATIONS_PREFS, Context.MODE_PRIVATE);
        if (migrations.getBoolean(KEY_MIGRATED_V2, false)) {
            return;
        }
        MusicEventTracker.instance(app).getDbExecutor().execute(() -> {
            if (migrations.getBoolean(KEY_MIGRATED_V2, false)) {
                return;
            }
            try {
                runMigration(app);
                migrations.edit()
                        .putBoolean(KEY_MIGRATED_V1, true)
                        .putBoolean(KEY_MIGRATED_V2, true)
                        .apply();
            } catch (Throwable t) {
                Log.w(TAG, "Legacy migration deferred after error: " + t.getMessage());
            }
        });
    }

    private static void runMigration(@NonNull Context app) {
        SQLiteDatabase db = GmieDatabaseHelper.instance(app).getWritableDatabase();
        long now = System.currentTimeMillis();
        // Legacy stores ("meetune", "meetune_cached", "meetune_search_history_prefs") are not account-scoped.
        // Attribute them strictly to "guest" instead of guessing account ownership.
        String guestKey = GmieModels.GUEST_ACCOUNT_KEY;

        SharedPreferences meetunePrefs = app.getSharedPreferences("meetune", Context.MODE_PRIVATE);
        SharedPreferences cachedPrefs = app.getSharedPreferences("meetune_cached", Context.MODE_PRIVATE);
        SharedPreferences searchPrefs = app.getSharedPreferences("meetune_search_history_prefs", Context.MODE_PRIVATE);

        int historyCount;
        int[] libraryCounts;
        int cachedCount;
        int searchCount;

        db.beginTransactionNonExclusive();
        try {
            MusicEventTracker.ensureProfileExists(db, guestKey, now);
            migrateUserSettings(db, guestKey, meetunePrefs, now);
            historyCount = migrateMusicHistory(db, guestKey, meetunePrefs, now);
            libraryCounts = migrateLocalLibrary(db, guestKey, meetunePrefs, now);
            cachedCount = migrateCachedSongs(db, guestKey, cachedPrefs);
            searchCount = migrateSearchHistory(db, guestKey, searchPrefs, now);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "v2 complete history=" + historyCount
                    + " plSaves=" + libraryCounts[0]
                    + " colSaves=" + libraryCounts[1]
                    + " cached=" + cachedCount
                    + " searches=" + searchCount);
        }
    }

    private static void migrateUserSettings(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull SharedPreferences prefs, long now) {
        seedFloatPref(db, accountKey, "meetune.volume", prefs.getFloat("volume", 1f), now);
        seedFloatPref(db, accountKey, "meetune.speed", prefs.getFloat("speed", 1f), now);
        seedFloatPref(db, accountKey, "meetune.crossfade_s", prefs.getInt("crossfade_s", 0), now);
        seedFloatPref(db, accountKey, "meetune.automix", prefs.getBoolean("automix", false) ? 1f : 0f, now);
        seedFloatPref(db, accountKey, "meetune.loudness", prefs.getBoolean("loudness", true) ? 1f : 0f, now);
        seedFloatPref(db, accountKey, "meetune.history_sync", prefs.getBoolean("history_sync", true) ? 1f : 0f, now);
        seedFloatPref(db, accountKey, "meetune.stream_quality", prefs.getInt("stream_quality", 0), now);
        if (prefs.contains("stream_quality_mobile")) {
            seedFloatPref(db, accountKey, "meetune.stream_quality_mobile", prefs.getInt("stream_quality_mobile", 0), now);
        }
    }

    private static void seedFloatPref(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull String key, float value, long now) {
        ContentValues cv = new ContentValues();
        cv.put("account_key", accountKey);
        cv.put("pref_key", key);
        cv.put("pref_value", value);
        cv.put("pref_text", (String) null);
        cv.put("updated_at", now);
        db.insertWithOnConflict(GmieDatabaseHelper.TABLE_USER_PREFERENCES, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
    }

    private static int migrateMusicHistory(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull SharedPreferences prefs, long now) {
        String raw = prefs.getString("history", "[]");
        JSONArray arr;
        try {
            arr = new JSONArray(raw);
        } catch (Throwable ignored) {
            return 0;
        }
        int count = 0;
        int len = arr.length();
        for (int i = 0; i < len; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String videoId = safeStr(o.optString("v", null));
            if (videoId == null) continue;
            TrackSnapshot snap = new TrackSnapshot(
                    videoId,
                    safeStr(o.optString("t", null)),
                    null,
                    safeStr(o.optString("a", null)),
                    null,
                    null,
                    0L,
                    null,
                    safeStr(o.optString("art", null)));
            long syntheticOrderTs = Math.max(1L, now - ((long) i * 1000L));
            seedTrackRowIfAbsent(db, accountKey, snap, 1, 0, syntheticOrderTs);
            count++;
        }
        return count;
    }

    private static int[] migrateLocalLibrary(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull SharedPreferences prefs, long now) {
        String raw = prefs.getString("local_library", "{}");
        JSONObject library;
        try {
            library = new JSONObject(raw);
        } catch (Throwable ignored) {
            return new int[]{0, 0};
        }

        // 1. Playlists (count distinct per-playlist saves without double-counting v1 rows)
        Map<String, Integer> existingBeforeByTrack = new HashMap<>();
        Map<String, Integer> newlyInsertedByTrack = new HashMap<>();
        Map<String, TrackSnapshot> sampleSnapByTrack = new HashMap<>();
        int insertedPlaylistSaves = 0;

        JSONArray playlists = library.optJSONArray("playlists");
        for (int i = 0; playlists != null && i < playlists.length(); i++) {
            JSONObject p = playlists.optJSONObject(i);
            if (p == null) continue;
            String pid = safeStr(p.optString("id", null));
            String metaJson;
            try {
                JSONObject meta = new JSONObject();
                meta.put("playlist_id", pid != null ? pid : "");
                metaJson = meta.toString();
            } catch (Exception ignored) {
                metaJson = null;
            }
            JSONArray songs = p.optJSONArray("songs");
            for (int j = 0; songs != null && j < songs.length(); j++) {
                JSONObject s = songs.optJSONObject(j);
                if (s == null) continue;
                String videoId = safeStr(s.optString("v", null));
                if (videoId == null) continue;
                if (!existingBeforeByTrack.containsKey(videoId)) {
                    existingBeforeByTrack.put(videoId, countExistingLegacyPlaylistSaves(db, accountKey, videoId));
                }
                TrackSnapshot snap = new TrackSnapshot(
                        videoId,
                        safeStr(s.optString("t", null)),
                        null,
                        safeStr(s.optString("a", null)),
                        null,
                        null,
                        0L,
                        null,
                        safeStr(s.optString("art", null)));
                if (!sampleSnapByTrack.containsKey(videoId)) {
                    sampleSnapByTrack.put(videoId, snap);
                }
                String eventId = "legacy_save_" + (pid != null ? pid : "pl") + "_" + videoId;
                boolean inserted = MusicEventTracker.insertEventIfNew(db, new MusicEvent(
                        eventId,
                        EventType.TRACK_SAVED,
                        snap.trackId,
                        snap.title,
                        null,
                        snap.artistName,
                        null,
                        null,
                        null,
                        Source.LEGACY_MIGRATION,
                        LEGACY_SESSION_ID,
                        accountKey,
                        now,
                        metaJson));
                if (inserted) {
                    newlyInsertedByTrack.put(videoId, newlyInsertedByTrack.getOrDefault(videoId, 0) + 1);
                    insertedPlaylistSaves++;
                }
            }
        }

        for (Map.Entry<String, TrackSnapshot> entry : sampleSnapByTrack.entrySet()) {
            String videoId = entry.getKey();
            int existing = existingBeforeByTrack.getOrDefault(videoId, 0);
            int newlyInserted = newlyInsertedByTrack.getOrDefault(videoId, 0);
            // v1 seeded save_count with MAX(save_count, 1) once per track regardless of playlist count.
            int missingSaveDelta = (existing > 0 ? existing - 1 : 0) + newlyInserted;
            if (missingSaveDelta > 0 || newlyInserted > 0) {
                upsertLegacyPlaylistSave(db, accountKey, entry.getValue(), Math.max(0, missingSaveDelta), now);
            }
        }

        // 2. Saved YouTube Music collections (albums, playlists, artists)
        int insertedCollectionSaves = 0;
        JSONArray savedCols = library.optJSONArray("saved");
        for (int i = 0; savedCols != null && i < savedCols.length(); i++) {
            JSONObject s = savedCols.optJSONObject(i);
            if (s == null) continue;
            String browseId = safeStr(s.optString("b", null));
            if (browseId == null) continue;
            String title = safeStr(s.optString("t", null));
            String subtitle = safeStr(s.optString("s", null));
            String albumId = (browseId.startsWith("MPRE") || browseId.startsWith("OLAK")) ? browseId : null;
            JSONObject meta = new JSONObject();
            try {
                meta.put("browse_id", browseId);
                meta.put("collection_save", true);
            } catch (Exception ignored) {
            }
            String eventId = "legacy_col_save_" + browseId;
            long syntheticTs = Math.max(1L, now - ((long) i * 1000L));
            if (MusicEventTracker.insertEventIfNew(db, new MusicEvent(
                    eventId,
                    EventType.TRACK_SAVED,
                    null,
                    title,
                    null,
                    subtitle,
                    albumId,
                    null,
                    null,
                    Source.LEGACY_MIGRATION,
                    LEGACY_SESSION_ID,
                    accountKey,
                    syntheticTs,
                    meta.toString()))) {
                insertedCollectionSaves++;
            }
        }
        return new int[]{insertedPlaylistSaves, insertedCollectionSaves};
    }

    private static int countExistingLegacyPlaylistSaves(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull String videoId) {
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS
                        + " WHERE account_key = ? AND track_id = ? AND event_type = ? AND source = ? AND event_id LIKE 'legacy_save_%'",
                new String[]{accountKey, videoId, EventType.TRACK_SAVED, Source.LEGACY_MIGRATION})) {
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        }
        return 0;
    }

    private static int migrateCachedSongs(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull SharedPreferences cachedPrefs) {
        int count = 0;
        Map<String, ?> all = cachedPrefs.getAll();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.endsWith("@") || !(entry.getValue() instanceof String)) continue;
            JSONObject o;
            try {
                o = new JSONObject((String) entry.getValue());
            } catch (Throwable ignored) {
                continue;
            }
            String keyVideoId = safeStr(key);
            if (keyVideoId == null) continue;
            // In meetune_cached JSON, "i" is the art URL and the SharedPreferences key is videoId.
            long cachedAt = cachedPrefs.getLong(keyVideoId + "@", 0L);
            long durMs = parseDurationMs(o.optString("d", null));
            TrackSnapshot snap = new TrackSnapshot(
                    keyVideoId,
                    safeStr(o.optString("t", null)),
                    null,
                    safeStr(o.optString("a", null)),
                    null,
                    null,
                    durMs,
                    null,
                    safeStr(o.optString("i", null)));
            enrichCachedTrackMetadata(db, accountKey, snap, cachedAt);
            count++;
        }
        return count;
    }

    private static int migrateSearchHistory(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull SharedPreferences searchPrefs, long now) {
        String raw = searchPrefs.getString("music_recent_queries", "[]");
        JSONArray arr;
        try {
            arr = new JSONArray(raw);
        } catch (Throwable ignored) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < arr.length(); i++) {
            String q = safeStr(arr.optString(i, null));
            if (q == null) continue;
            String eventId = "legacy_search_" + MusicEventTracker.shortSha256(q.toLowerCase(Locale.ROOT));
            long syntheticTs = Math.max(1L, now - ((long) i * 1000L));
            if (MusicEventTracker.insertEventIfNew(db, new MusicEvent(
                    eventId,
                    EventType.SEARCH_SUBMITTED,
                    null, null, null, null, null, null,
                    q,
                    Source.LEGACY_MIGRATION,
                    LEGACY_SESSION_ID,
                    accountKey,
                    syntheticTs,
                    null))) {
                count++;
            }
        }
        return count;
    }

    private static void seedTrackRowIfAbsent(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull TrackSnapshot t,
            int playCount, int saveCount, long ts) {
        if (t.trackId == null) return;
        ContentValues insert = new ContentValues();
        insert.put("account_key", accountKey);
        insert.put("track_id", t.trackId);
        insert.put("title", t.title);
        insert.put("artist_id", t.artistId);
        insert.put("artist_name", t.artistName);
        insert.put("album_id", t.albumId);
        insert.put("album_name", t.albumName);
        insert.put("duration_ms", t.durationMs);
        insert.put("music_video_type", t.musicVideoType);
        insert.put("art_url", t.artUrl);
        insert.put("play_count", playCount);
        insert.put("qualified_play_count", 0);
        insert.put("completion_count", 0);
        insert.put("skip_count", 0);
        insert.put("like_count", 0);
        insert.put("dislike_count", 0);
        insert.put("save_count", saveCount);
        insert.put("replay_count", 0);
        insert.put("total_listening_ms", 0L);
        insert.put("last_interaction_timestamp", ts);
        long res = db.insertWithOnConflict(
                GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS, null, insert, SQLiteDatabase.CONFLICT_IGNORE);
        if (res == -1L && (t.title != null || t.artistName != null || t.artUrl != null)) {
            db.execSQL("UPDATE " + GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS + " SET "
                            + "title = COALESCE(title, ?), "
                            + "artist_name = COALESCE(artist_name, ?), "
                            + "art_url = COALESCE(art_url, ?) "
                            + "WHERE account_key = ? AND track_id = ?",
                    new Object[]{t.title, t.artistName, t.artUrl, accountKey, t.trackId});
        }
    }

    private static void upsertLegacyPlaylistSave(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull TrackSnapshot t,
            int saveDelta, long ts) {
        if (t.trackId == null) return;
        ContentValues insert = new ContentValues();
        insert.put("account_key", accountKey);
        insert.put("track_id", t.trackId);
        insert.put("title", t.title);
        insert.put("artist_id", t.artistId);
        insert.put("artist_name", t.artistName);
        insert.put("album_id", t.albumId);
        insert.put("album_name", t.albumName);
        insert.put("duration_ms", t.durationMs);
        insert.put("music_video_type", t.musicVideoType);
        insert.put("art_url", t.artUrl);
        insert.put("play_count", 0);
        insert.put("qualified_play_count", 0);
        insert.put("completion_count", 0);
        insert.put("skip_count", 0);
        insert.put("like_count", 0);
        insert.put("dislike_count", 0);
        insert.put("save_count", Math.max(0, saveDelta));
        insert.put("replay_count", 0);
        insert.put("total_listening_ms", 0L);
        insert.put("last_interaction_timestamp", ts);
        long res = db.insertWithOnConflict(
                GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS, null, insert, SQLiteDatabase.CONFLICT_IGNORE);
        if (res == -1L) {
            db.execSQL("UPDATE " + GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS + " SET "
                            + "title = COALESCE(title, ?), "
                            + "artist_name = COALESCE(artist_name, ?), "
                            + "art_url = COALESCE(art_url, ?), "
                            + "save_count = save_count + ?, "
                            + "last_interaction_timestamp = CASE WHEN last_interaction_timestamp <= 0 THEN ? ELSE last_interaction_timestamp END "
                            + "WHERE account_key = ? AND track_id = ?",
                    new Object[]{t.title, t.artistName, t.artUrl, Math.max(0, saveDelta), ts, accountKey, t.trackId});
        }
    }

    private static void enrichCachedTrackMetadata(
            @NonNull SQLiteDatabase db, @NonNull String accountKey, @NonNull TrackSnapshot t, long cachedAt) {
        if (t.trackId == null) return;
        ContentValues insert = new ContentValues();
        insert.put("account_key", accountKey);
        insert.put("track_id", t.trackId);
        insert.put("title", t.title);
        insert.put("artist_id", t.artistId);
        insert.put("artist_name", t.artistName);
        insert.put("album_id", t.albumId);
        insert.put("album_name", t.albumName);
        insert.put("duration_ms", t.durationMs);
        insert.put("music_video_type", t.musicVideoType);
        insert.put("art_url", t.artUrl);
        insert.put("play_count", 0);
        insert.put("qualified_play_count", 0);
        insert.put("completion_count", 0);
        insert.put("skip_count", 0);
        insert.put("like_count", 0);
        insert.put("dislike_count", 0);
        insert.put("save_count", 0);
        insert.put("replay_count", 0);
        insert.put("total_listening_ms", 0L);
        insert.put("last_interaction_timestamp", cachedAt);
        long res = db.insertWithOnConflict(
                GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS, null, insert, SQLiteDatabase.CONFLICT_IGNORE);
        if (res == -1L) {
            db.execSQL("UPDATE " + GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS + " SET "
                            + "title = COALESCE(title, ?), "
                            + "artist_name = COALESCE(artist_name, ?), "
                            + "duration_ms = CASE WHEN duration_ms <= 0 AND ? > 0 THEN ? ELSE duration_ms END, "
                            + "art_url = COALESCE(art_url, ?), "
                            + "last_interaction_timestamp = CASE WHEN last_interaction_timestamp <= 0 AND ? > 0 THEN ? ELSE last_interaction_timestamp END "
                            + "WHERE account_key = ? AND track_id = ?",
                    new Object[]{t.title, t.artistName, t.durationMs, t.durationMs, t.artUrl, cachedAt, cachedAt, accountKey, t.trackId});
        }
    }

    @Nullable
    static String safeStr(@Nullable String s) {
        return GmieModels.emptyToNull(s);
    }

    static long parseDurationMs(@Nullable String text) {
        if (text == null || text.trim().isEmpty()) return 0L;
        Matcher m = DURATION_PATTERN.matcher(text.trim());
        if (!m.find()) return 0L;
        try {
            long first = Long.parseLong(m.group(1));
            long second = Long.parseLong(m.group(2));
            String thirdStr = m.group(3);
            if (thirdStr != null) {
                long third = Long.parseLong(thirdStr);
                return ((first * 3600L) + (second * 60L) + third) * 1000L;
            }
            return ((first * 60L) + second) * 1000L;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
