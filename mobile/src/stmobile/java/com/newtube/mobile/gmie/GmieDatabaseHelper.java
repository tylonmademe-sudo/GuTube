package com.newtube.mobile.gmie;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;

/**
 * Isolated SQLite persistence layer for GMIE ({@code meetune_gmie.db}).
 * Uses Android native {@link SQLiteOpenHelper} with WAL enabled and zero main-thread access.
 */
public final class GmieDatabaseHelper extends SQLiteOpenHelper {
    private static final String TAG = "GMIE_DB";
    public static final String DATABASE_NAME = "meetune_gmie.db";
    public static final int DATABASE_VERSION = 2;

    public static final String TABLE_PROFILES = "gmie_profiles";
    public static final String TABLE_MUSIC_EVENTS = "music_events";
    public static final String TABLE_TRACK_INTERACTIONS = "track_interactions";
    public static final String TABLE_USER_PREFERENCES = "user_preferences";
    public static final String TABLE_ARTIST_PREFERENCES = "artist_preferences";
    public static final String TABLE_RECOMMENDATION_HISTORY = "recommendation_history";
    public static final String TABLE_TASTE_ENTITIES = "taste_entities";
    public static final String TABLE_TASTE_PROCESSED_EVENTS = "taste_processed_events";

    private static volatile GmieDatabaseHelper sInstance;

    public static GmieDatabaseHelper instance(@NonNull Context context) {
        GmieDatabaseHelper current = sInstance;
        if (current == null) {
            synchronized (GmieDatabaseHelper.class) {
                current = sInstance;
                if (current == null) {
                    current = new GmieDatabaseHelper(context.getApplicationContext());
                    sInstance = current;
                }
            }
        }
        return current;
    }

    /** Test-only reset so Robolectric tests with fresh Application contexts do not reuse a stale helper. */
    public static synchronized void resetInstanceForTests() {
        if (sInstance != null) {
            try {
                sInstance.close();
            } catch (Exception ignored) {
            }
            sInstance = null;
        }
    }

    private GmieDatabaseHelper(@NonNull Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
        db.enableWriteAheadLogging();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        createSchemaV1(db);
        migrateToV2(db);
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Initialized database " + DATABASE_NAME + " schema v" + DATABASE_VERSION);
        }
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Opened " + DATABASE_NAME + " v" + db.getVersion());
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            migrateToV2(db);
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Migrated " + DATABASE_NAME + " from v" + oldVersion + " to v2");
            }
        }
    }

    private static void migrateToV2(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_TASTE_ENTITIES + " ("
                + "account_key TEXT NOT NULL REFERENCES " + TABLE_PROFILES + "(account_key) ON DELETE CASCADE, "
                + "entity_type TEXT NOT NULL, "
                + "entity_id TEXT NOT NULL, "
                + "display_name TEXT, "
                + "short_term_score REAL NOT NULL DEFAULT 0, "
                + "long_term_score REAL NOT NULL DEFAULT 0, "
                + "positive_weight REAL NOT NULL DEFAULT 0, "
                + "negative_weight REAL NOT NULL DEFAULT 0, "
                + "evidence_count INTEGER NOT NULL DEFAULT 0 CHECK (evidence_count >= 0), "
                + "play_signals INTEGER NOT NULL DEFAULT 0 CHECK (play_signals >= 0), "
                + "completion_signals INTEGER NOT NULL DEFAULT 0 CHECK (completion_signals >= 0), "
                + "like_signals INTEGER NOT NULL DEFAULT 0 CHECK (like_signals >= 0), "
                + "dislike_signals INTEGER NOT NULL DEFAULT 0 CHECK (dislike_signals >= 0), "
                + "save_signals INTEGER NOT NULL DEFAULT 0 CHECK (save_signals >= 0), "
                + "skip_signals INTEGER NOT NULL DEFAULT 0 CHECK (skip_signals >= 0), "
                + "replay_signals INTEGER NOT NULL DEFAULT 0 CHECK (replay_signals >= 0), "
                + "search_signals INTEGER NOT NULL DEFAULT 0 CHECK (search_signals >= 0), "
                + "confidence REAL NOT NULL DEFAULT 0, "
                + "affinity_score REAL NOT NULL DEFAULT 0, "
                + "last_signal_at INTEGER NOT NULL DEFAULT 0, "
                + "last_decayed_at INTEGER NOT NULL DEFAULT 0, "
                + "explanation_json TEXT, "
                + "PRIMARY KEY (account_key, entity_type, entity_id)"
                + ")");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_taste_entities_lookup "
                + "ON " + TABLE_TASTE_ENTITIES + "(account_key, entity_type, affinity_score DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_taste_entities_recent "
                + "ON " + TABLE_TASTE_ENTITIES + "(account_key, entity_type, last_signal_at DESC)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_TASTE_PROCESSED_EVENTS + " ("
                + "event_id TEXT PRIMARY KEY NOT NULL REFERENCES " + TABLE_MUSIC_EVENTS + "(event_id) ON DELETE CASCADE, "
                + "account_key TEXT NOT NULL, "
                + "processed_at INTEGER NOT NULL"
                + ")");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_taste_processed_account "
                + "ON " + TABLE_TASTE_PROCESSED_EVENTS + "(account_key, processed_at DESC)");
    }

    private static void createSchemaV1(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_PROFILES + " ("
                + "account_key TEXT PRIMARY KEY NOT NULL, "
                + "created_at INTEGER NOT NULL, "
                + "last_active_at INTEGER NOT NULL"
                + ")");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_MUSIC_EVENTS + " ("
                + "event_id TEXT PRIMARY KEY NOT NULL, "
                + "event_type TEXT NOT NULL, "
                + "track_id TEXT, "
                + "title TEXT, "
                + "artist_id TEXT, "
                + "artist_name TEXT, "
                + "album_id TEXT, "
                + "album_name TEXT, "
                + "search_query TEXT, "
                + "source TEXT NOT NULL, "
                + "session_id TEXT NOT NULL, "
                + "account_key TEXT NOT NULL REFERENCES " + TABLE_PROFILES + "(account_key) ON DELETE CASCADE, "
                + "event_timestamp INTEGER NOT NULL, "
                + "event_metadata TEXT"
                + ")");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_music_events_type_ts "
                + "ON " + TABLE_MUSIC_EVENTS + "(event_type, event_timestamp DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_music_events_track_ts "
                + "ON " + TABLE_MUSIC_EVENTS + "(track_id, event_timestamp DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_music_events_account_ts "
                + "ON " + TABLE_MUSIC_EVENTS + "(account_key, event_timestamp DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_music_events_session "
                + "ON " + TABLE_MUSIC_EVENTS + "(session_id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_TRACK_INTERACTIONS + " ("
                + "account_key TEXT NOT NULL REFERENCES " + TABLE_PROFILES + "(account_key) ON DELETE CASCADE, "
                + "track_id TEXT NOT NULL, "
                + "title TEXT, "
                + "artist_id TEXT, "
                + "artist_name TEXT, "
                + "album_id TEXT, "
                + "album_name TEXT, "
                + "duration_ms INTEGER NOT NULL DEFAULT 0, "
                + "music_video_type TEXT, "
                + "art_url TEXT, "
                + "play_count INTEGER NOT NULL DEFAULT 0 CHECK (play_count >= 0), "
                + "qualified_play_count INTEGER NOT NULL DEFAULT 0 CHECK (qualified_play_count >= 0), "
                + "completion_count INTEGER NOT NULL DEFAULT 0 CHECK (completion_count >= 0), "
                + "skip_count INTEGER NOT NULL DEFAULT 0 CHECK (skip_count >= 0), "
                + "like_count INTEGER NOT NULL DEFAULT 0 CHECK (like_count >= 0), "
                + "dislike_count INTEGER NOT NULL DEFAULT 0 CHECK (dislike_count >= 0), "
                + "save_count INTEGER NOT NULL DEFAULT 0 CHECK (save_count >= 0), "
                + "replay_count INTEGER NOT NULL DEFAULT 0 CHECK (replay_count >= 0), "
                + "total_listening_ms INTEGER NOT NULL DEFAULT 0 CHECK (total_listening_ms >= 0), "
                + "last_interaction_timestamp INTEGER NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (account_key, track_id)"
                + ")");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_track_interactions_track "
                + "ON " + TABLE_TRACK_INTERACTIONS + "(track_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_track_interactions_last_ts "
                + "ON " + TABLE_TRACK_INTERACTIONS + "(account_key, last_interaction_timestamp DESC)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_USER_PREFERENCES + " ("
                + "account_key TEXT NOT NULL REFERENCES " + TABLE_PROFILES + "(account_key) ON DELETE CASCADE, "
                + "pref_key TEXT NOT NULL, "
                + "pref_value REAL NOT NULL DEFAULT 0, "
                + "pref_text TEXT, "
                + "updated_at INTEGER NOT NULL, "
                + "PRIMARY KEY (account_key, pref_key)"
                + ")");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_ARTIST_PREFERENCES + " ("
                + "account_key TEXT NOT NULL REFERENCES " + TABLE_PROFILES + "(account_key) ON DELETE CASCADE, "
                + "artist_id TEXT NOT NULL, "
                + "artist_name TEXT, "
                + "play_count INTEGER NOT NULL DEFAULT 0 CHECK (play_count >= 0), "
                + "skip_count INTEGER NOT NULL DEFAULT 0 CHECK (skip_count >= 0), "
                + "like_count INTEGER NOT NULL DEFAULT 0 CHECK (like_count >= 0), "
                + "dislike_count INTEGER NOT NULL DEFAULT 0 CHECK (dislike_count >= 0), "
                + "affinity_score REAL NOT NULL DEFAULT 0, "
                + "last_interaction_timestamp INTEGER NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (account_key, artist_id)"
                + ")");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_artist_preferences_last_ts "
                + "ON " + TABLE_ARTIST_PREFERENCES + "(account_key, last_interaction_timestamp DESC)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_RECOMMENDATION_HISTORY + " ("
                + "rec_id TEXT PRIMARY KEY NOT NULL, "
                + "account_key TEXT NOT NULL REFERENCES " + TABLE_PROFILES + "(account_key) ON DELETE CASCADE, "
                + "track_id TEXT, "
                + "artist_id TEXT, "
                + "rec_source TEXT NOT NULL, "
                + "shelf_title TEXT, "
                + "rank_position INTEGER NOT NULL DEFAULT 0, "
                + "score REAL NOT NULL DEFAULT 0, "
                + "shown_at INTEGER NOT NULL, "
                + "clicked INTEGER NOT NULL DEFAULT 0, "
                + "clicked_at INTEGER NOT NULL DEFAULT 0, "
                + "feedback_type TEXT"
                + ")");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_recommendation_history_account_ts "
                + "ON " + TABLE_RECOMMENDATION_HISTORY + "(account_key, shown_at DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_recommendation_history_track "
                + "ON " + TABLE_RECOMMENDATION_HISTORY + "(track_id, shown_at DESC)");
    }
}
