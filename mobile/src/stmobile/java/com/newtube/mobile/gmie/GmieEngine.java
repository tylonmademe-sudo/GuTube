package com.newtube.mobile.gmie;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.ui.meetune.MeeTune;

/**
 * Facade entry point for GMIE Phase 1 (Database, Event Tracker, Playback Session Trackers, Migration).
 */
public final class GmieEngine {
    private static volatile boolean sInitialized;

    private GmieEngine() {
    }

    /** Initializes GMIE database warmup and one-time async migration off the main thread. */
    public static void initAsync(@NonNull Context context) {
        Context app = context.getApplicationContext();
        MusicEventTracker tracker = MusicEventTracker.instance(app);
        if (!sInitialized) {
            sInitialized = true;
            tracker.getDbExecutor().execute(() -> GmieDatabaseHelper.instance(app).getWritableDatabase());
            GmieLegacyMigrator.migrateAsync(app);
            TasteLearningEngine.instance(app).scheduleIncrementalLearn();
        }
    }

    @NonNull
    public static MusicEventTracker tracker(@NonNull Context context) {
        return MusicEventTracker.instance(context);
    }

    @NonNull
    public static TasteLearningEngine tasteEngine(@NonNull Context context) {
        return TasteLearningEngine.instance(context);
    }

    @NonNull
    public static TrackSnapshot snapshotFromVideo(@Nullable Video video) {
        return MeeTune.trackSnapshot(video);
    }
}
