package com.newtube.mobile.gmie;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.ProvenanceInfo;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.ui.meetune.MeeTune;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Asynchronous event collector and query facade for GMIE.
 *
 * <p>All SQLite reads and writes execute exclusively on a dedicated single-thread database executor
 * ({@code gmie-db}), never on the Android main thread and never on {@code MeeTune.WORKER}.
 * Failures are logged and swallowed so database issues never crash playback or the UI.
 */
public final class MusicEventTracker {
    private static final String TAG = "GMIE_Tracker";

    private static final int BATCH_FLUSH_SIZE = 8;
    private static final long BATCH_FLUSH_DELAY_MS = 2_500L;
    private static final long DEDUP_WINDOW_MS = 2_000L;
    private static final int MAX_DEDUP_KEYS = 128;
    private static final int MAX_PROVENANCE_ENTRIES = 256;
    private static final int PRUNE_EVERY_N_FLUSHES = 50;

    private static volatile int sRetentionMaxEvents = 10_000;
    private static volatile long sRetentionMaxAgeMs = 90L * 24L * 60L * 60L * 1000L;

    private static volatile MusicEventTracker sInstance;

    private final Context mAppContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mDbExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gmie-db");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final ScheduledExecutorService mFlushScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "gmie-flush");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    private final Object mQueueLock = new Object();
    private final List<PendingOperation> mPending = new ArrayList<>();
    @Nullable
    private ScheduledFuture<?> mScheduledFlush;
    private int mFlushCount;

    private final Map<String, Long> mRecentDedup = Collections.synchronizedMap(
            new LinkedHashMap<String, Long>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_DEDUP_KEYS;
                }
            });

    private final Map<String, Deque<ProvenanceInfo>> mProvenanceQueueByTrack = new ConcurrentHashMap<>();
    private final List<String> mProvenanceOrder = Collections.synchronizedList(new ArrayList<>());
    private final AtomicBoolean mHasUnlearnedEvents = new AtomicBoolean(false);

    private volatile @Nullable String mActiveBrowseSessionId;
    private volatile @Nullable String mLastSearchQuery;
    private volatile @Nullable String mActiveSearchJourneyId;

    public static MusicEventTracker instance(@NonNull Context context) {
        MusicEventTracker current = sInstance;
        if (current == null) {
            synchronized (MusicEventTracker.class) {
                current = sInstance;
                if (current == null) {
                    current = new MusicEventTracker(context.getApplicationContext());
                    sInstance = current;
                }
            }
        }
        return current;
    }

    private MusicEventTracker(@NonNull Context appContext) {
        mAppContext = appContext;
    }

    public static void setRetentionPolicy(int maxEvents, long maxAgeDays) {
        sRetentionMaxEvents = Math.max(500, maxEvents);
        sRetentionMaxAgeMs = Math.max(1L, maxAgeDays) * 24L * 60L * 60L * 1000L;
    }

    @NonNull
    public ExecutorService getDbExecutor() {
        return mDbExecutor;
    }

    public static boolean isOnDbExecutor() {
        return "gmie-db".equals(Thread.currentThread().getName());
    }

    public boolean hasUnlearnedEvents() {
        return mHasUnlearnedEvents.get();
    }

    /**
     * Resolves a deterministic local profile key without guessing user identity.
     * Uses {@code "guest"} whenever signed out or account identity is unavailable.
     */
    @NonNull
    public static String resolveAccountKey(@NonNull Context context) {
        try {
            return com.newtube.mobile.ui.signin.UniversalSessionManager
                    .instance(context)
                    .getCanonicalAccountKey();
        } catch (Throwable ignored) {
            return GmieModels.GUEST_ACCOUNT_KEY;
        }
    }

    /**
     * Transition boundary called immediately after {@code UniversalSessionManager} flips
     * the canonical snapshot. Clears outgoing transient provenance/dedup state and submits
     * all currently pending events to {@code gmie-db} inside {@link #mQueueLock}.
     */
    public void onSessionIdentityTransition() {
        synchronized (mRecentDedup) {
            mRecentDedup.clear();
        }
        synchronized (mProvenanceQueueByTrack) {
            mProvenanceQueueByTrack.clear();
        }
        mActiveBrowseSessionId = null;
        mActiveSearchJourneyId = null;
        flushAsync();
    }

    @NonNull
    private String getBrowseSessionId() {
        String id = mActiveBrowseSessionId;
        if (id == null) {
            id = "browse_" + UUID.randomUUID().toString();
            mActiveBrowseSessionId = id;
        }
        return id;
    }

    public void noteProvenance(@Nullable String trackId, @NonNull String source,
                               @Nullable String searchQuery, @Nullable String detailId) {
        noteProvenance(trackId, source, searchQuery, detailId,
                Source.SEARCH.equals(source) ? mActiveSearchJourneyId : null);
    }

    public void noteProvenance(@Nullable String trackId, @NonNull String source,
                               @Nullable String searchQuery, @Nullable String detailId,
                               @Nullable String searchJourneyId) {
        if (trackId == null || trackId.trim().isEmpty()) return;
        ProvenanceInfo info = new ProvenanceInfo(
                source, searchQuery, detailId, searchJourneyId, System.currentTimeMillis());
        Deque<ProvenanceInfo> queue = mProvenanceQueueByTrack.computeIfAbsent(trackId, k -> new ArrayDeque<>(4));
        synchronized (queue) {
            while (queue.size() >= 6) {
                queue.removeFirst();
            }
            queue.addLast(info);
        }
        synchronized (mProvenanceOrder) {
            mProvenanceOrder.remove(trackId);
            mProvenanceOrder.add(trackId);
            while (mProvenanceOrder.size() > MAX_PROVENANCE_ENTRIES) {
                String oldest = mProvenanceOrder.remove(0);
                mProvenanceQueueByTrack.remove(oldest);
            }
        }
    }

    @NonNull
    public ProvenanceInfo consumeOrPeekProvenance(@Nullable String trackId, @NonNull String fallbackSource) {
        if (trackId != null) {
            Deque<ProvenanceInfo> queue = mProvenanceQueueByTrack.get(trackId);
            if (queue != null) {
                synchronized (queue) {
                    long now = System.currentTimeMillis();
                    while (!queue.isEmpty()) {
                        ProvenanceInfo head = queue.peekFirst();
                        if (head == null || (now - head.recordedAtMs) >= 30L * 60_000L) {
                            queue.removeFirst();
                            continue;
                        }
                        if (queue.size() > 1) {
                            queue.removeFirst();
                        }
                        return head;
                    }
                }
            }
        }
        return new ProvenanceInfo(fallbackSource, null, null, null, System.currentTimeMillis());
    }

    @NonNull
    public ProvenanceInfo peekOrFallbackProvenance(@Nullable String trackId, @NonNull String fallbackSource) {
        return consumeOrPeekProvenance(trackId, fallbackSource);
    }

    // ------------------------------------------------------------------------- Search & Browse Events

    public void recordSearchSubmitted(@NonNull String query, int filterChipIndex, @NonNull String filterLabel) {
        String trimmed = GmieModels.emptyToNull(query);
        if (trimmed == null) return;
        mLastSearchQuery = trimmed;
        String journeyId = "sj_" + UUID.randomUUID().toString();
        mActiveSearchJourneyId = journeyId;
        JSONObject meta = new JSONObject();
        try {
            meta.put("filter_index", filterChipIndex);
            meta.put("filter_label", filterLabel);
            meta.put("journey_id", journeyId);
        } catch (JSONException ignored) {
        }
        String accountKey = resolveAccountKey(mAppContext);
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                EventType.SEARCH_SUBMITTED,
                null,
                null,
                null,
                null,
                null,
                null,
                trimmed,
                Source.SEARCH,
                getBrowseSessionId(),
                accountKey,
                System.currentTimeMillis(),
                meta.toString());
        GmieObservability.emit(GmieDiagnosticEvent.Category.SEARCH, "SEARCH_INTENT_UPDATED",
                "SEARCH", journeyId, "query=" + trimmed, 0L, GmieDiagnosticEvent.Outcome.SUCCESS,
                "Search submitted: '" + trimmed + "'", null);
        enqueue(PendingOperation.eventOnly(event), false,
                "search:" + accountKey + ":" + trimmed.toLowerCase(Locale.ROOT) + ":" + filterChipIndex);
    }

    public void recordSearchResultSelected(@NonNull TrackSnapshot target, @Nullable String queryOverride,
                                           int filterChipIndex, boolean isTopResult, @Nullable String browseId,
                                           @Nullable String browseTitle) {
        String q = GmieModels.emptyToNull(queryOverride);
        if (q == null) q = mLastSearchQuery;
        String journeyId = mActiveSearchJourneyId;
        if (target.trackId != null) {
            noteProvenance(target.trackId, Source.SEARCH, q, browseId, journeyId);
        }
        JSONObject meta = new JSONObject();
        try {
            meta.put("filter_index", filterChipIndex);
            meta.put("top_result", isTopResult);
            if (browseId != null) meta.put("browse_id", browseId);
            if (browseTitle != null) meta.put("browse_title", browseTitle);
            if (journeyId != null) meta.put("journey_id", journeyId);
        } catch (JSONException ignored) {
        }
        String accountKey = resolveAccountKey(mAppContext);
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                EventType.SEARCH_RESULT_SELECTED,
                target.trackId,
                target.title != null ? target.title : browseTitle,
                target.artistId,
                target.artistName,
                target.albumId,
                target.albumName,
                q,
                Source.SEARCH,
                getBrowseSessionId(),
                accountKey,
                System.currentTimeMillis(),
                meta.toString());
        String dedupTarget = target.trackId != null ? target.trackId : (browseId != null ? browseId : "unknown");
        enqueue(PendingOperation.eventOnly(event), false, "search_pick:" + accountKey + ":" + dedupTarget);
    }

    public void recordBrowseOpened(@NonNull String eventType, @NonNull String browseId,
                                   @Nullable String title, @Nullable String artistName,
                                   @NonNull String source) {
        if (browseId.trim().isEmpty()) return;
        String artistId = EventType.ARTIST_OPENED.equals(eventType) ? browseId : null;
        String albumId = EventType.ALBUM_OPENED.equals(eventType) ? browseId : null;
        JSONObject meta = new JSONObject();
        try {
            meta.put("browse_id", browseId);
        } catch (JSONException ignored) {
        }
        String accountKey = resolveAccountKey(mAppContext);
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                eventType,
                null,
                GmieModels.emptyToNull(title),
                artistId,
                GmieModels.emptyToNull(artistName),
                albumId,
                EventType.ALBUM_OPENED.equals(eventType) ? GmieModels.emptyToNull(title) : null,
                Source.SEARCH.equals(source) ? mLastSearchQuery : null,
                source,
                getBrowseSessionId(),
                accountKey,
                System.currentTimeMillis(),
                meta.toString());
        enqueue(PendingOperation.eventOnly(event), false, eventType + ":" + accountKey + ":" + browseId);
    }

    // ------------------------------------------------------------------------- Explicit Feedback Events

    public void notifyRatingCleared(@Nullable String trackId) {
        if (trackId == null || trackId.trim().isEmpty()) return;
        String acct = resolveAccountKey(mAppContext);
        synchronized (mRecentDedup) {
            mRecentDedup.remove(EventType.TRACK_LIKED + ":" + acct + ":" + trackId);
            mRecentDedup.remove(EventType.TRACK_DISLIKED + ":" + acct + ":" + trackId);
            mRecentDedup.remove(EventType.TRACK_LIKED + ":" + trackId);
            mRecentDedup.remove(EventType.TRACK_DISLIKED + ":" + trackId);
        }
    }

    public void recordRating(@NonNull TrackSnapshot track, boolean like, @NonNull String source) {
        if (track.trackId == null) return;
        String eventType = like ? EventType.TRACK_LIKED : EventType.TRACK_DISLIKED;
        String oppositeType = like ? EventType.TRACK_DISLIKED : EventType.TRACK_LIKED;
        String accountKey = resolveAccountKey(mAppContext);
        synchronized (mRecentDedup) {
            // Switching like <-> dislike clears the opposite rating dedup window cleanly.
            mRecentDedup.remove(oppositeType + ":" + accountKey + ":" + track.trackId);
        }
        long now = System.currentTimeMillis();
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                eventType,
                track.trackId,
                track.title,
                track.artistId,
                track.artistName,
                track.albumId,
                track.albumName,
                null,
                source,
                getBrowseSessionId(),
                accountKey,
                now,
                null);
        TrackDelta delta = new TrackDelta(0, 0, 0, 0, like ? 1 : 0, like ? 0 : 1, 0, 0, 0L);
        enqueue(PendingOperation.withTrackDelta(event, track, delta), true,
                eventType + ":" + accountKey + ":" + track.trackId);
    }

    public void recordTrackSaved(@NonNull TrackSnapshot track, @NonNull String source, @Nullable String containerId) {
        if (track.trackId == null) return;
        JSONObject meta = new JSONObject();
        try {
            if (containerId != null) meta.put("container_id", containerId);
        } catch (JSONException ignored) {
        }
        String accountKey = resolveAccountKey(mAppContext);
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                EventType.TRACK_SAVED,
                track.trackId,
                track.title,
                track.artistId,
                track.artistName,
                track.albumId,
                track.albumName,
                null,
                source,
                getBrowseSessionId(),
                accountKey,
                System.currentTimeMillis(),
                meta.length() > 0 ? meta.toString() : null);
        TrackDelta delta = new TrackDelta(0, 0, 0, 0, 0, 0, 1, 0, 0L);
        enqueue(PendingOperation.withTrackDelta(event, track, delta), true,
                EventType.TRACK_SAVED + ":" + accountKey + ":" + track.trackId + ":" + (containerId != null ? containerId : ""));
    }

    public void recordCollectionSaved(@NonNull String browseId, @Nullable String title, @Nullable String artistName,
                                      @NonNull String source) {
        if (browseId.trim().isEmpty()) return;
        JSONObject meta = new JSONObject();
        try {
            meta.put("browse_id", browseId);
            meta.put("collection_save", true);
        } catch (JSONException ignored) {
        }
        String accountKey = resolveAccountKey(mAppContext);
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                EventType.TRACK_SAVED,
                null,
                GmieModels.emptyToNull(title),
                null,
                GmieModels.emptyToNull(artistName),
                browseId.startsWith("MPRE") || browseId.startsWith("OLAK") ? browseId : null,
                null,
                null,
                source,
                getBrowseSessionId(),
                accountKey,
                System.currentTimeMillis(),
                meta.toString());
        enqueue(PendingOperation.eventOnly(event), true, "col_save:" + accountKey + ":" + browseId);
    }

    // ------------------------------------------------------------------------- Playback Lifecycle Events

    void recordPlaybackEvent(
            @NonNull String eventType,
            @NonNull TrackSnapshot track,
            @NonNull String source,
            @Nullable String searchQuery,
            @NonNull String playbackSessionId,
            @Nullable String metadataJson,
            @NonNull TrackDelta delta,
            boolean immediateFlush) {
        recordPlaybackEvent(
                eventType, track, source, searchQuery, playbackSessionId,
                metadataJson, delta, immediateFlush, null);
    }

    void recordPlaybackEvent(
            @NonNull String eventType,
            @NonNull TrackSnapshot track,
            @NonNull String source,
            @Nullable String searchQuery,
            @NonNull String playbackSessionId,
            @Nullable String metadataJson,
            @NonNull TrackDelta delta,
            boolean immediateFlush,
            @Nullable String accountKeyOverride) {
        if (track.trackId == null) return;
        String accountKey = GmieModels.emptyToNull(accountKeyOverride);
        if (accountKey == null) {
            accountKey = resolveAccountKey(mAppContext);
        }
        MusicEvent event = new MusicEvent(
                UUID.randomUUID().toString(),
                eventType,
                track.trackId,
                track.title,
                track.artistId,
                track.artistName,
                track.albumId,
                track.albumName,
                searchQuery,
                source,
                playbackSessionId,
                accountKey,
                System.currentTimeMillis(),
                metadataJson);
        // Playback lifecycle events already enforce strict per-session deduplication in PlaybackSessionTracker.
        enqueue(PendingOperation.withTrackDelta(event, track, delta), immediateFlush, null);
    }

    void recordListeningDeltaOnly(
            @NonNull TrackSnapshot track,
            int qualifiedDelta,
            long listenDeltaMs) {
        recordListeningDeltaOnly(track, qualifiedDelta, listenDeltaMs, null);
    }

    void recordListeningDeltaOnly(
            @NonNull TrackSnapshot track,
            int qualifiedDelta,
            long listenDeltaMs,
            @Nullable String accountKeyOverride) {
        if (track.trackId == null || (qualifiedDelta <= 0 && listenDeltaMs <= 0)) return;
        String accountKey = GmieModels.emptyToNull(accountKeyOverride);
        if (accountKey == null) {
            accountKey = resolveAccountKey(mAppContext);
        }
        TrackDelta delta = new TrackDelta(0, qualifiedDelta, 0, 0, 0, 0, 0, 0, listenDeltaMs);
        enqueue(PendingOperation.deltaOnly(accountKey, track, delta, System.currentTimeMillis()), false, null);
    }

    public void updateTrackMetadata(@NonNull TrackSnapshot track) {
        if (track.trackId == null) return;
        String accountKey = resolveAccountKey(mAppContext);
        enqueue(PendingOperation.deltaOnly(accountKey, track, TrackDelta.EMPTY, System.currentTimeMillis()), false, null);
    }

    // ------------------------------------------------------------------------- Queue & Flushing

    private void enqueue(@NonNull PendingOperation op, boolean immediateFlush, @Nullable String dedupKey) {
        if (!GmieObservability.isEnabled(mAppContext)) {
            return;
        }
        if (dedupKey != null) {
            long now = System.currentTimeMillis();
            synchronized (mRecentDedup) {
                Long last = mRecentDedup.get(dedupKey);
                if (last != null && (now - last) < DEDUP_WINDOW_MS) {
                    return;
                }
                mRecentDedup.put(dedupKey, now);
            }
        }
        boolean shouldFlushNow;
        synchronized (mQueueLock) {
            mPending.add(op);
            mHasUnlearnedEvents.set(true);
            shouldFlushNow = immediateFlush || mPending.size() >= BATCH_FLUSH_SIZE;
            if (!shouldFlushNow && mScheduledFlush == null) {
                mScheduledFlush = mFlushScheduler.schedule(this::flushAsync, BATCH_FLUSH_DELAY_MS, TimeUnit.MILLISECONDS);
            } else if (shouldFlushNow && mScheduledFlush != null) {
                mScheduledFlush.cancel(false);
                mScheduledFlush = null;
            }
        }
        if (shouldFlushNow) {
            flushAsync();
        }
    }

    public void flushAsync() {
        synchronized (mQueueLock) {
            final List<PendingOperation> batch = drainPendingLocked();
            if (batch.isEmpty()) return;
            // Submit inside mQueueLock so FIFO execution order on gmie-db matches drain order.
            mDbExecutor.execute(() -> writeBatchAndLearnOnDb(batch, 500));
        }
    }

    @NonNull
    public Future<Integer> flushAndLearnAsync(int maxLearnEvents) {
        final List<PendingOperation> batch = drainPendingLocked();
        return mDbExecutor.submit(() -> writeBatchAndLearnOnDb(batch, maxLearnEvents));
    }

    public int flushAndLearnSyncOnDbThread(int maxLearnEvents) {
        final List<PendingOperation> batch = drainPendingLocked();
        return writeBatchAndLearnOnDb(batch, maxLearnEvents);
    }

    @NonNull
    private List<PendingOperation> drainPendingLocked() {
        synchronized (mQueueLock) {
            if (mScheduledFlush != null) {
                mScheduledFlush.cancel(false);
                mScheduledFlush = null;
            }
            if (mPending.isEmpty()) return Collections.emptyList();
            List<PendingOperation> batch = new ArrayList<>(mPending);
            mPending.clear();
            return batch;
        }
    }

    /**
     * Authoritative single-path DB write + inline incremental learning on {@code gmie-db}.
     * Eliminates nested executor submissions and maintains {@link #mHasUnlearnedEvents} safely.
     */
    private int writeBatchAndLearnOnDb(@NonNull List<PendingOperation> batch, int maxLearnEvents) {
        try {
            SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getWritableDatabase();
            if (!batch.isEmpty()) {
                db.beginTransactionNonExclusive();
                try {
                    for (PendingOperation op : batch) {
                        ensureProfileExists(db, op.accountKey, op.timestampMs);
                        if (op.event != null) {
                            insertEvent(db, op.event);
                        }
                        if (op.track != null && op.track.trackId != null) {
                            upsertTrackInteraction(db, op.accountKey, op.track, op.delta, op.timestampMs);
                        }
                    }
                    if (++mFlushCount % PRUNE_EVERY_N_FLUSHES == 0) {
                        pruneOldEvents(db, System.currentTimeMillis());
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "writeBatch size=" + batch.size() + " flushCount=" + mFlushCount);
                }
            }
            int learned = TasteLearningEngine.instance(mAppContext).learnIncrementalSync(maxLearnEvents);
            boolean moreInDb = TasteProfileRepository.hasUnprocessedEvents(db);
            synchronized (mQueueLock) {
                mHasUnlearnedEvents.set(!mPending.isEmpty() || moreInDb);
            }
            return learned;
        } catch (Throwable t) {
            Log.w(TAG, "writeBatchAndLearnOnDb failed: " + t.getMessage());
            GmieObservability.emit(GmieDiagnosticEvent.Category.ERROR, "ENGINE_ERROR",
                    "DB", null, "writeBatchAndLearnOnDb", 0L, GmieDiagnosticEvent.Outcome.FAILED,
                    "DB batch write/learn failed", t.getMessage());
            return 0;
        }
    }

    static void ensureProfileExists(@NonNull SQLiteDatabase db, @NonNull String accountKey, long ts) {
        ContentValues profile = new ContentValues();
        profile.put("account_key", accountKey);
        profile.put("created_at", ts);
        profile.put("last_active_at", ts);
        db.insertWithOnConflict(GmieDatabaseHelper.TABLE_PROFILES, null, profile, SQLiteDatabase.CONFLICT_IGNORE);

        ContentValues touch = new ContentValues();
        touch.put("last_active_at", ts);
        db.update(GmieDatabaseHelper.TABLE_PROFILES, touch, "account_key = ?", new String[]{accountKey});
    }

    static void insertEvent(@NonNull SQLiteDatabase db, @NonNull MusicEvent e) {
        insertEventIfNew(db, e);
    }

    static boolean insertEventIfNew(@NonNull SQLiteDatabase db, @NonNull MusicEvent e) {
        ContentValues cv = new ContentValues();
        cv.put("event_id", e.eventId);
        cv.put("event_type", e.eventType);
        cv.put("track_id", e.trackId);
        cv.put("title", e.title);
        cv.put("artist_id", e.artistId);
        cv.put("artist_name", e.artistName);
        cv.put("album_id", e.albumId);
        cv.put("album_name", e.albumName);
        cv.put("search_query", e.searchQuery);
        cv.put("source", e.source);
        cv.put("session_id", e.sessionId);
        cv.put("account_key", e.accountKey);
        cv.put("event_timestamp", e.eventTimestamp);
        cv.put("event_metadata", e.eventMetadata);
        return db.insertWithOnConflict(GmieDatabaseHelper.TABLE_MUSIC_EVENTS, null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L;
    }

    static void upsertTrackInteraction(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            @NonNull TrackSnapshot t,
            @NonNull TrackDelta d,
            long ts) {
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
        insert.put("play_count", Math.max(0, d.playDelta));
        insert.put("qualified_play_count", Math.max(0, d.qualifiedPlayDelta));
        insert.put("completion_count", Math.max(0, d.completionDelta));
        insert.put("skip_count", Math.max(0, d.skipDelta));
        insert.put("like_count", Math.max(0, d.likeDelta));
        insert.put("dislike_count", Math.max(0, d.dislikeDelta));
        insert.put("save_count", Math.max(0, d.saveDelta));
        insert.put("replay_count", Math.max(0, d.replayDelta));
        insert.put("total_listening_ms", Math.max(0L, d.listeningMsDelta));
        insert.put("last_interaction_timestamp", ts);
        long inserted = db.insertWithOnConflict(
                GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS, null, insert, SQLiteDatabase.CONFLICT_IGNORE);
        if (inserted != -1L) {
            return;
        }
        // Standard SQLite update compatible with Android API 24+ (SQLite 3.9+ without UPSERT clause).
        db.execSQL("UPDATE " + GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS + " SET "
                        + "title = COALESCE(?, title), "
                        + "artist_id = COALESCE(?, artist_id), "
                        + "artist_name = COALESCE(?, artist_name), "
                        + "album_id = COALESCE(?, album_id), "
                        + "album_name = COALESCE(?, album_name), "
                        + "duration_ms = CASE WHEN duration_ms <= 0 AND ? > 0 THEN ? ELSE duration_ms END, "
                        + "music_video_type = COALESCE(?, music_video_type), "
                        + "art_url = COALESCE(?, art_url), "
                        + "play_count = play_count + ?, "
                        + "qualified_play_count = qualified_play_count + ?, "
                        + "completion_count = completion_count + ?, "
                        + "skip_count = skip_count + ?, "
                        + "like_count = like_count + ?, "
                        + "dislike_count = dislike_count + ?, "
                        + "save_count = save_count + ?, "
                        + "replay_count = replay_count + ?, "
                        + "total_listening_ms = total_listening_ms + ?, "
                        + "last_interaction_timestamp = MAX(last_interaction_timestamp, ?) "
                        + "WHERE account_key = ? AND track_id = ?",
                new Object[]{
                        t.title, t.artistId, t.artistName, t.albumId, t.albumName,
                        t.durationMs, t.durationMs,
                        t.musicVideoType, t.artUrl,
                        d.playDelta, d.qualifiedPlayDelta, d.completionDelta, d.skipDelta,
                        d.likeDelta, d.dislikeDelta, d.saveDelta, d.replayDelta, d.listeningMsDelta,
                        ts, accountKey, t.trackId
                });
    }

    private static void pruneOldEvents(@NonNull SQLiteDatabase db, long nowMs) {
        long cutoff = nowMs - sRetentionMaxAgeMs;
        int expired = db.delete(
                GmieDatabaseHelper.TABLE_MUSIC_EVENTS,
                "event_timestamp < ?",
                new String[]{String.valueOf(cutoff)});
        int maxRowsPerAccount = sRetentionMaxEvents;
        List<String> accounts = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT DISTINCT account_key FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS, null)) {
            while (c.moveToNext()) {
                String acct = c.getString(0);
                if (acct != null) {
                    accounts.add(acct);
                }
            }
        }
        for (String acct : accounts) {
            db.execSQL("DELETE FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS
                            + " WHERE account_key = ? AND event_id IN ("
                            + "SELECT event_id FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS
                            + " WHERE account_key = ? ORDER BY event_timestamp DESC LIMIT -1 OFFSET ?)",
                    new Object[]{acct, acct, maxRowsPerAccount});
        }
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "pruneOldEvents expired=" + expired + " accounts=" + accounts.size() + " cap=" + maxRowsPerAccount);
        }
    }

    // ------------------------------------------------------------------------- Safe Async Read APIs

    public void getRecentEvents(int limit, @NonNull Consumer<List<MusicEvent>> callback) {
        final int safeLimit = Math.max(1, Math.min(limit, 500));
        final String accountKey = resolveAccountKey(mAppContext);
        mDbExecutor.execute(() -> {
            List<MusicEvent> out = new ArrayList<>();
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getReadableDatabase();
                try (Cursor c = db.query(
                        GmieDatabaseHelper.TABLE_MUSIC_EVENTS,
                        null,
                        "account_key = ?",
                        new String[]{accountKey},
                        null, null,
                        "event_timestamp DESC",
                        String.valueOf(safeLimit))) {
                    while (c.moveToNext()) {
                        out.add(readEvent(c));
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "getRecentEvents failed: " + t.getMessage());
            }
            mMainHandler.post(() -> callback.accept(out));
        });
    }

    public void getTrackInteraction(@NonNull String trackId, @NonNull Consumer<TrackInteraction> callback) {
        final String accountKey = resolveAccountKey(mAppContext);
        mDbExecutor.execute(() -> {
            TrackInteraction result = null;
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getReadableDatabase();
                try (Cursor c = db.query(
                        GmieDatabaseHelper.TABLE_TRACK_INTERACTIONS,
                        null,
                        "account_key = ? AND track_id = ?",
                        new String[]{accountKey, trackId},
                        null, null, null, "1")) {
                    if (c.moveToFirst()) {
                        result = readTrackInteraction(c);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "getTrackInteraction failed: " + t.getMessage());
            }
            TrackInteraction finalResult = result;
            mMainHandler.post(() -> callback.accept(finalResult));
        });
    }

    public void getEventCount(@NonNull Consumer<Integer> callback) {
        mDbExecutor.execute(() -> {
            int count = 0;
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getReadableDatabase();
                try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS, null)) {
                    if (c.moveToFirst()) count = c.getInt(0);
                }
            } catch (Throwable t) {
                Log.w(TAG, "getEventCount failed: " + t.getMessage());
            }
            int finalCount = count;
            mMainHandler.post(() -> callback.accept(finalCount));
        });
    }

    private static MusicEvent readEvent(Cursor c) {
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
                c.getString(c.getColumnIndexOrThrow("event_metadata"))
        );
    }

    private static TrackInteraction readTrackInteraction(Cursor c) {
        return new TrackInteraction(
                c.getString(c.getColumnIndexOrThrow("account_key")),
                c.getString(c.getColumnIndexOrThrow("track_id")),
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
                c.getLong(c.getColumnIndexOrThrow("last_interaction_timestamp"))
        );
    }

    @NonNull
    static String shortSha256(@NonNull String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < bytes.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", bytes[i]));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(input.hashCode());
        }
    }

    static final class TrackDelta {
        static final TrackDelta EMPTY = new TrackDelta(0, 0, 0, 0, 0, 0, 0, 0, 0L);
        final int playDelta;
        final int qualifiedPlayDelta;
        final int completionDelta;
        final int skipDelta;
        final int likeDelta;
        final int dislikeDelta;
        final int saveDelta;
        final int replayDelta;
        final long listeningMsDelta;

        TrackDelta(int playDelta, int qualifiedPlayDelta, int completionDelta, int skipDelta,
                   int likeDelta, int dislikeDelta, int saveDelta, int replayDelta, long listeningMsDelta) {
            this.playDelta = playDelta;
            this.qualifiedPlayDelta = qualifiedPlayDelta;
            this.completionDelta = completionDelta;
            this.skipDelta = skipDelta;
            this.likeDelta = likeDelta;
            this.dislikeDelta = dislikeDelta;
            this.saveDelta = saveDelta;
            this.replayDelta = replayDelta;
            this.listeningMsDelta = Math.max(0L, listeningMsDelta);
        }
    }

    private static final class PendingOperation {
        @NonNull final String accountKey;
        @Nullable final MusicEvent event;
        @Nullable final TrackSnapshot track;
        @NonNull final TrackDelta delta;
        final long timestampMs;

        private PendingOperation(@NonNull String accountKey, @Nullable MusicEvent event,
                                 @Nullable TrackSnapshot track, @NonNull TrackDelta delta, long timestampMs) {
            this.accountKey = accountKey;
            this.event = event;
            this.track = track;
            this.delta = delta;
            this.timestampMs = timestampMs;
        }

        static PendingOperation eventOnly(@NonNull MusicEvent event) {
            return new PendingOperation(event.accountKey, event, null, TrackDelta.EMPTY, event.eventTimestamp);
        }

        static PendingOperation withTrackDelta(@NonNull MusicEvent event, @NonNull TrackSnapshot track,
                                               @NonNull TrackDelta delta) {
            return new PendingOperation(event.accountKey, event, track, delta, event.eventTimestamp);
        }

        static PendingOperation deltaOnly(@NonNull String accountKey, @NonNull TrackSnapshot track,
                                          @NonNull TrackDelta delta, long ts) {
            return new PendingOperation(accountKey, null, track, delta, ts);
        }
    }
}
