package com.newtube.mobile.gmie;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Adaptive Learning Engine coordinator for GMIE Phase 2.
 *
 * <p>Executes incremental learning and profile queries exclusively on {@link MusicEventTracker#getDbExecutor()}
 * so playback and UI threads are never blocked.
 */
public final class TasteLearningEngine {
    private static final String TAG = "GMIE_TasteEngine";
    private static final int DEFAULT_LEARN_LIMIT = 500;

    private static volatile TasteLearningEngine sInstance;

    public interface TasteGenerationListener {
        void onTasteGenerationChanged(long generation);
    }

    private final Context mAppContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean mLearnScheduled = new AtomicBoolean(false);
    private final AtomicLong mTasteGeneration = new AtomicLong(0L);
    private final CopyOnWriteArrayList<TasteGenerationListener> mListeners = new CopyOnWriteArrayList<>();

    public static TasteLearningEngine instance(@NonNull Context context) {
        TasteLearningEngine current = sInstance;
        if (current == null) {
            synchronized (TasteLearningEngine.class) {
                current = sInstance;
                if (current == null) {
                    current = new TasteLearningEngine(context.getApplicationContext());
                    sInstance = current;
                }
            }
        }
        return current;
    }

    private TasteLearningEngine(@NonNull Context appContext) {
        mAppContext = appContext;
    }

    /** Coalesces incremental learning requests onto the dedicated {@code gmie-db} executor. */
    public void scheduleIncrementalLearn() {
        if (!GmieObservability.isEnabled(mAppContext)) {
            GmieObservability.emit(GmieDiagnosticEvent.Category.TASTE_LEARNING, "LEARNING_SKIPPED",
                    GmieDiagnosticsRepository.instance().getActiveSurface(), null, "disabled", 0L,
                    GmieDiagnosticEvent.Outcome.SKIPPED, "Learning skipped because GMIE is OFF", null);
            return;
        }
        if (!mLearnScheduled.compareAndSet(false, true)) {
            return;
        }
        MusicEventTracker.instance(mAppContext).getDbExecutor().execute(() -> {
            mLearnScheduled.set(false);
            learnIncrementalSync(DEFAULT_LEARN_LIMIT);
        });
    }

    /**
     * Safely ensures any pending queued events are flushed and learned on {@code gmie-db}
     * before feed generation, avoiding self-deadlock when already on {@code gmie-db}.
     */
    public void awaitPendingLearn(long timeoutMs) {
        if (!GmieObservability.isEnabled(mAppContext)) return;
        MusicEventTracker tracker = MusicEventTracker.instance(mAppContext);
        if (!tracker.hasUnlearnedEvents()) return;
        if (MusicEventTracker.isOnDbExecutor()) {
            tracker.flushAndLearnSyncOnDbThread(DEFAULT_LEARN_LIMIT);
            return;
        }
        try {
            tracker.flushAndLearnAsync(DEFAULT_LEARN_LIMIT)
                    .get(Math.max(50L, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
            // Timeout or execution failure: feed generation proceeds with current DB state.
        }
    }

    public void learnIncrementalAsync(@Nullable Consumer<Integer> callback) {
        MusicEventTracker.instance(mAppContext).getDbExecutor().execute(() -> {
            int learned = learnIncrementalSync(DEFAULT_LEARN_LIMIT);
            if (callback != null) {
                mMainHandler.post(() -> callback.accept(learned));
            }
        });
    }

    public long getTasteGeneration() {
        return mTasteGeneration.get();
    }

    public void addTasteGenerationListener(@NonNull TasteGenerationListener listener) {
        mListeners.addIfAbsent(listener);
    }

    public void removeTasteGenerationListener(@NonNull TasteGenerationListener listener) {
        mListeners.remove(listener);
    }

    public int learnIncrementalSync(int maxEvents) {
        if (!GmieObservability.isEnabled(mAppContext)) {
            GmieObservability.emit(GmieDiagnosticEvent.Category.TASTE_LEARNING, "LEARNING_SKIPPED",
                    GmieDiagnosticsRepository.instance().getActiveSurface(), null, "disabled", 0L,
                    GmieDiagnosticEvent.Outcome.SKIPPED, "Incremental learning skipped (GMIE OFF)", null);
            return 0;
        }
        long startNs = System.nanoTime();
        GmieDiagnosticsRepository diag = GmieDiagnosticsRepository.instance();
        diag.setEngineState(GmieDiagnosticsRepository.EngineState.LEARNING, null);
        try {
            SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getWritableDatabase();
            int learned = TasteProfileRepository.processUnprocessedEvents(db, maxEvents);
            long durMs = (System.nanoTime() - startNs) / 1_000_000L;
            if (learned > 0) {
                long newGen = mTasteGeneration.incrementAndGet();
                GmieObservability.emit(GmieDiagnosticEvent.Category.TASTE_LEARNING, "TASTE_PROFILE_UPDATED",
                        diag.getActiveSurface(), null, "gen=" + newGen + " events=" + learned, durMs,
                        GmieDiagnosticEvent.Outcome.SUCCESS,
                        "Processed " + learned + " event(s); tasteGen=" + newGen, null);
                if (!mListeners.isEmpty()) {
                    mMainHandler.post(() -> {
                        for (TasteGenerationListener listener : mListeners) {
                            listener.onTasteGenerationChanged(newGen);
                        }
                    });
                }
            }
            if (BuildConfig.DEBUG && learned > 0) {
                String acct = MusicEventTracker.resolveAccountKey(mAppContext);
                ProfileSummary summary = TasteProfileRepository.getProfileSummary(
                        db, acct, 5, System.currentTimeMillis());
                Log.d(TAG, "learned=" + learned + " " + TasteModelDiagnostics.formatOneLineSummary(summary));
            }
            diag.setEngineState(GmieDiagnosticsRepository.EngineState.IDLE, null);
            return learned;
        } catch (Throwable t) {
            Log.w(TAG, "learnIncrementalSync failed: " + t.getMessage());
            GmieObservability.emit(GmieDiagnosticEvent.Category.ERROR, "ENGINE_ERROR",
                    diag.getActiveSurface(), null, "learnIncrementalSync", 0L,
                    GmieDiagnosticEvent.Outcome.FAILED, "Taste learning failed", t.getMessage());
            diag.setEngineState(GmieDiagnosticsRepository.EngineState.ERROR, null);
            return 0;
        }
    }

    public void getProfileSummaryAsync(int topLimit, @NonNull Consumer<ProfileSummary> callback) {
        final String accountKey = MusicEventTracker.resolveAccountKey(mAppContext);
        final int safeLimit = Math.max(1, Math.min(topLimit, 50));
        MusicEventTracker.instance(mAppContext).getDbExecutor().execute(() -> {
            ProfileSummary summary;
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getReadableDatabase();
                summary = TasteProfileRepository.getProfileSummary(db, accountKey, safeLimit, System.currentTimeMillis());
            } catch (Throwable t) {
                Log.w(TAG, "getProfileSummaryAsync failed: " + t.getMessage());
                summary = new ProfileSummary(
                        accountKey, System.currentTimeMillis(), 0, 0, 0, 0, 0,
                        Collections.emptyList(), Collections.emptyList(),
                        Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
            }
            ProfileSummary result = summary;
            mMainHandler.post(() -> callback.accept(result));
        });
    }

    public void getTopPreferencesAsync(
            @NonNull String entityType,
            int limit,
            @NonNull Consumer<List<TastePreference>> callback) {
        final String accountKey = MusicEventTracker.resolveAccountKey(mAppContext);
        final int safeLimit = Math.max(1, Math.min(limit, 100));
        MusicEventTracker.instance(mAppContext).getDbExecutor().execute(() -> {
            List<TastePreference> list;
            try {
                SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getReadableDatabase();
                list = TasteProfileRepository.getTopPreferences(
                        db, accountKey, entityType, safeLimit, System.currentTimeMillis());
            } catch (Throwable t) {
                Log.w(TAG, "getTopPreferencesAsync failed: " + t.getMessage());
                list = Collections.emptyList();
            }
            List<TastePreference> result = list;
            mMainHandler.post(() -> callback.accept(result));
        });
    }
}
