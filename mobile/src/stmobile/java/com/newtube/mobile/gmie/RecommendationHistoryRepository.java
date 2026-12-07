package com.newtube.mobile.gmie;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages recommendation impressions, click attribution, and recent-impression fatigue
 * using the existing v2 {@code recommendation_history} table on {@code gmie-db}.
 */
public final class RecommendationHistoryRepository {
    private static final String TAG = "GMIE_RecHistory";
    public static final long IMPRESSION_FATIGUE_WINDOW_MS = 24L * 60L * 60L * 1000L;
    private static final int MAX_SESSION_DEDUP_IDS = 512;
    private static final int MAX_RECENT_IMPRESSION_ROWS = 200;

    private static volatile RecommendationHistoryRepository sInstance;

    private final Context mAppContext;
    private final Map<String, Boolean> mLoggedImpressions = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_SESSION_DEDUP_IDS;
                }
            });

    public static RecommendationHistoryRepository instance(@NonNull Context context) {
        RecommendationHistoryRepository current = sInstance;
        if (current == null) {
            synchronized (RecommendationHistoryRepository.class) {
                current = sInstance;
                if (current == null) {
                    current = new RecommendationHistoryRepository(context.getApplicationContext());
                    sInstance = current;
                }
            }
        }
        return current;
    }

    private RecommendationHistoryRepository(@NonNull Context appContext) {
        mAppContext = appContext;
    }

    /**
     * Records an impression at most once per {@code recId} when the item is genuinely bound on screen.
     */
    public void recordImpressionOnceAsync(
            @Nullable String recId,
            @Nullable String trackId,
            @Nullable String artistId,
            @NonNull String recSource,
            @Nullable String shelfTitle,
            int rankPosition,
            double score) {
        if (recId == null || recId.trim().isEmpty()) return;
        synchronized (mLoggedImpressions) {
            if (mLoggedImpressions.containsKey(recId)) {
                return;
            }
            mLoggedImpressions.put(recId, Boolean.TRUE);
        }
        final String accountKey = MusicEventTracker.resolveAccountKey(mAppContext);
        final long shownAt = System.currentTimeMillis();
        MusicEventTracker.instance(mAppContext).getDbExecutor().execute(() -> {
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getWritableDatabase();
                recordImpressionSync(db, recId, accountKey, trackId, artistId,
                        recSource, shelfTitle, rankPosition, score, shownAt);
            } catch (Throwable t) {
                Log.w(TAG, "recordImpressionOnceAsync failed: " + t.getMessage());
            }
        });
    }

    /**
     * Attributes a user click to the exact {@code recId} of the presented recommendation.
     */
    public void recordClickAsync(@Nullable String recId) {
        if (recId == null || recId.trim().isEmpty()) return;
        final long clickedAt = System.currentTimeMillis();
        MusicEventTracker.instance(mAppContext).getDbExecutor().execute(() -> {
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getWritableDatabase();
                recordClickSync(db, recId, clickedAt);
            } catch (Throwable t) {
                Log.w(TAG, "recordClickAsync failed: " + t.getMessage());
            }
        });
    }

    public static void recordImpressionSync(
            @NonNull SQLiteDatabase db,
            @NonNull String recId,
            @NonNull String accountKey,
            @Nullable String trackId,
            @Nullable String artistId,
            @NonNull String recSource,
            @Nullable String shelfTitle,
            int rankPosition,
            double score,
            long shownAtMs) {
        MusicEventTracker.ensureProfileExists(db, accountKey, shownAtMs);
        ContentValues cv = new ContentValues();
        cv.put("rec_id", recId);
        cv.put("account_key", accountKey);
        cv.put("track_id", GmieModels.emptyToNull(trackId));
        cv.put("artist_id", GmieModels.emptyToNull(artistId));
        cv.put("rec_source", recSource);
        cv.put("shelf_title", GmieModels.emptyToNull(shelfTitle));
        cv.put("rank_position", Math.max(0, rankPosition));
        cv.put("score", score);
        cv.put("shown_at", shownAtMs);
        cv.put("clicked", 0);
        cv.put("clicked_at", 0L);
        db.insertWithOnConflict(
                GmieDatabaseHelper.TABLE_RECOMMENDATION_HISTORY, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
    }

    public static void recordClickSync(
            @NonNull SQLiteDatabase db,
            @NonNull String recId,
            long clickedAtMs) {
        ContentValues cv = new ContentValues();
        cv.put("clicked", 1);
        cv.put("clicked_at", clickedAtMs);
        cv.put("feedback_type", "CLICK");
        db.update(
                GmieDatabaseHelper.TABLE_RECOMMENDATION_HISTORY,
                cv,
                "rec_id = ?",
                new String[]{recId});
    }

    /**
     * Returns bounded unclicked impression counts per trackId within the last 24h for fatigue scoring.
     */
    @NonNull
    public static Map<String, Integer> getRecentImpressionCounts(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            long nowMs) {
        return getRecentImpressionCounts(db, Collections.singletonList(accountKey), nowMs);
    }

    @NonNull
    public static Map<String, Integer> getRecentImpressionCounts(
            @NonNull SQLiteDatabase db,
            @NonNull List<String> accountKeys,
            long nowMs) {
        Map<String, Integer> counts = new HashMap<>();
        if (accountKeys.isEmpty()) return counts;
        long cutoff = Math.max(0L, nowMs - IMPRESSION_FATIGUE_WINDOW_MS);
        try (Cursor c = db.query(
                GmieDatabaseHelper.TABLE_RECOMMENDATION_HISTORY,
                new String[]{"track_id", "COUNT(*)"},
                TasteProfileRepository.buildAccountInClause(accountKeys)
                        + " AND shown_at >= ? AND clicked = 0 AND track_id IS NOT NULL",
                TasteProfileRepository.appendAccountArgs(accountKeys, String.valueOf(cutoff)),
                "track_id", null,
                "MAX(shown_at) DESC",
                String.valueOf(MAX_RECENT_IMPRESSION_ROWS))) {
            while (c.moveToNext()) {
                String trackId = c.getString(0);
                int count = c.getInt(1);
                if (trackId != null && count > 0) {
                    counts.put(trackId, count);
                }
            }
        } catch (Throwable ignored) {
        }
        return counts;
    }
}
