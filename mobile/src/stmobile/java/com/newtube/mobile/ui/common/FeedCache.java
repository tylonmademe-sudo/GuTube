package com.newtube.mobile.ui.common;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Process-wide stale-while-revalidate snapshots of the feed grids, keyed by section id.
 * The shared presenters (BrowsePresenter etc.) keep only Observable factories, so every
 * activity recreation refetches from the network into an EMPTY grid behind a spinner.
 * This cache lets a grid repaint its previous snapshot instantly while that refetch runs;
 * the fresh result then replaces it through the normal update path. Since the browse TTL,
 * a repainted snapshot can be the CURRENT content (no refetch follows), so the in-memory
 * snapshot must stay paginatable — see the group retention below.
 *
 * DISK LAYER (round 2): the sections are additionally persisted on Browse onStop and
 * restored on the first in-memory miss of the process, so even a COLD start paints cards
 * immediately. A disk-restored {@link Video} has no live {@link VideoGroup} behind it
 * (Video.group is a WeakReference that serialization can't capture), so a restored
 * snapshot is DISPLAY-ONLY until the cold-start refetch replaces it — which always
 * happens, because the presenter's browse TTL is in-memory and empty on a fresh process.
 * The snapshots implicitly belong to the signed-in account: {@link #clear()} (wired to
 * the account-change listener) wipes memory AND disk, so whatever is on disk was written
 * by the currently selected account.
 */
public final class FeedCache {
    private static final String TAG = FeedCache.class.getSimpleName();
    /** Disk cap: a couple of screenfuls — enough to kill the skeleton, cheap to parse. */
    private static final int MAX_PERSISTED_PER_SECTION = 40;
    private static final String SNAPSHOT_DIR = "feed_snapshots";
    private static final Object LOCK = new Object();
    private static final Map<Integer, List<Video>> sSnapshots = new HashMap<>();
    /**
     * Video.group is a WeakReference (upstream memory-leak fix) and the adapter holds only
     * Videos, so once a load's rx chain ends nothing keeps the VideoGroups alive. After any
     * GC a repainted snapshot would answer getGroup()==null and scroll-end pagination dies
     * (continueGroup needs the group's nextPageKey). Pin the snapshot's distinct groups for
     * exactly as long as the snapshot itself lives: replaced on put(), dropped on clear().
     */
    private static final Map<Integer, List<VideoGroup>> sSnapshotGroups = new HashMap<>();
    /**
     * NEWTUBE(motion): sections whose snapshot came from disk and has not been replaced by this
     * process's own fetch - last session's cards (see {@link #isFromLastSession}).
     */
    private static final Set<Integer> sFromLastSession = new HashSet<>();
    /** One disk attempt per section per process — a missing/corrupt file shouldn't be re-read. */
    private static final Set<Integer> sDiskRestoreTried = new HashSet<>();
    /** Sections whose async disk restore is currently queued or running on {@link #DISK_IO}. */
    private static final Set<Integer> sRestorePending = new HashSet<>();
    /** Pending callbacks waiting for an in-flight async restore of a section. */
    private static final Map<Integer, List<Consumer<List<Video>>>> sRestoreCallbacks = new HashMap<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    /** Incremented on clear() so in-flight disk reads/writes from a prior account cannot commit. */
    private static long sGeneration;
    /** Per-section put() generation so a slower disk restore cannot overwrite a newer put(). */
    private static final Map<Integer, Long> sSectionPutGeneration = new HashMap<>();
    private static volatile Context sAppContext;
    @androidx.annotation.VisibleForTesting
    static volatile Runnable sBeforeDiskReadForTest;
    @androidx.annotation.VisibleForTesting
    static volatile java.util.function.IntConsumer sOnSectionReadForTest;

    private FeedCache() {
    }

    /** Current cache generation; incremented on every {@link #clear()}. */
    public static long generation() {
        synchronized (LOCK) {
            return sGeneration;
        }
    }

    /** Call once from Application.onCreate — the disk layer needs a context for filesDir. */
    public static void init(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        final Context resolved = app != null ? app : context;
        final long gen;
        synchronized (LOCK) {
            sAppContext = resolved;
            gen = sGeneration;
        }
        DISK_IO.execute(() -> prewarmSnapshots(resolved, gen));
    }

    public static void put(int sectionId, List<Video> videos) {
        if (videos == null || videos.isEmpty()) {
            return;
        }
        // NEWTUBE(shelf-tail): the whole grid, not its first 120 cards. A section repainted within
        // its TTL IS the current content - no refetch follows - and it used to come back cut at 120:
        // everything loaded past that (a deep Home, a long Subscriptions scroll) was gone while the
        // presenter's tail carried on from where the reader had been. The snapshot holds the same
        // Video objects the grid already holds; only the disk copy stays small (persist()).
        List<Video> snapshot = new ArrayList<>(videos);

        // Identity set: a deep feed has hundreds of cards over dozens of shelves, and this runs on
        // the main thread after every grid update.
        Set<VideoGroup> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<VideoGroup> groups = new ArrayList<>();
        for (Video video : snapshot) {
            VideoGroup group = video.getGroup();
            if (group != null && seen.add(group)) {
                groups.add(group);
            }
        }
        synchronized (LOCK) {
            sSnapshots.put(sectionId, snapshot);
            sFromLastSession.remove(sectionId);
            sSnapshotGroups.put(sectionId, groups);
            sSectionPutGeneration.merge(sectionId, 1L, Long::sum);
        }
    }

    /** Snapshot copy, or null when the section was never loaded this process. */
    public static List<Video> get(int sectionId) {
        synchronized (LOCK) {
            List<Video> cached = sSnapshots.get(sectionId);
            return cached == null ? null : new ArrayList<>(cached);
        }
    }

    /**
     * Like {@link #get} but schedules an asynchronous persisted-snapshot restore on {@link #DISK_IO}
     * on the first in-memory miss without blocking the calling thread or holding the cache lock
     * during disk I/O. If pre-warmed (or once the async restore completes), returns a copy.
     */
    public static List<Video> getOrRestore(int sectionId) {
        return getOrRestore(sectionId, null);
    }

    /**
     * Like {@link #getOrRestore(int)}, plus an optional {@code onRestored} callback invoked on the
     * main thread if and when an asynchronous disk restore completes for {@code sectionId}. When a
     * snapshot is already in memory, it is returned synchronously and {@code onRestored} is not
     * invoked.
     */
    @Nullable
    public static List<Video> getOrRestore(int sectionId, @Nullable Consumer<List<Video>> onRestored) {
        final Context context;
        final long gen;
        final long putGen;
        final boolean startRestore;
        synchronized (LOCK) {
            List<Video> cached = sSnapshots.get(sectionId);
            if (cached != null) {
                return new ArrayList<>(cached);
            }
            context = sAppContext;
            if (context == null) {
                return null;
            }
            if (sDiskRestoreTried.add(sectionId)) {
                sRestorePending.add(sectionId);
                if (onRestored != null) {
                    sRestoreCallbacks.computeIfAbsent(sectionId, k -> new ArrayList<>()).add(onRestored);
                }
                gen = sGeneration;
                putGen = sSectionPutGeneration.getOrDefault(sectionId, 0L);
                startRestore = true;
            } else {
                if (onRestored != null && sRestorePending.contains(sectionId)) {
                    sRestoreCallbacks.computeIfAbsent(sectionId, k -> new ArrayList<>()).add(onRestored);
                }
                return null;
            }
        }
        if (startRestore) {
            DISK_IO.execute(() -> restoreSectionAsync(context, sectionId, gen, putGen));
        }
        return null;
    }

    private static void prewarmSnapshots(Context context, long gen) {
        File dir = snapshotDir(context);
        File homeFile = new File(dir, MediaGroup.TYPE_HOME + ".snap");
        if (homeFile.isFile()) {
            prewarmSectionFile(context, MediaGroup.TYPE_HOME, gen);
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            if (!name.endsWith(".snap")) {
                continue;
            }
            int sectionId;
            try {
                sectionId = Integer.parseInt(name.substring(0, name.length() - 5));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (sectionId == MediaGroup.TYPE_HOME) {
                continue;
            }
            prewarmSectionFile(context, sectionId, gen);
        }
    }

    private static void prewarmSectionFile(Context context, int sectionId, long gen) {
        final long putGen;
        synchronized (LOCK) {
            if (sGeneration != gen || sSnapshots.containsKey(sectionId) || !sDiskRestoreTried.add(sectionId)) {
                return;
            }
            sRestorePending.add(sectionId);
            putGen = sSectionPutGeneration.getOrDefault(sectionId, 0L);
        }
        restoreSectionAsync(context, sectionId, gen, putGen);
    }

    private static void restoreSectionAsync(Context context, int sectionId, long gen, long putGen) {
        synchronized (LOCK) {
            if (sGeneration != gen
                    || sSectionPutGeneration.getOrDefault(sectionId, 0L) != putGen
                    || sSnapshots.containsKey(sectionId)) {
                sRestorePending.remove(sectionId);
                sRestoreCallbacks.remove(sectionId);
                return;
            }
        }
        List<Video> restored = readSnapshotFile(context, sectionId);
        final List<Consumer<List<Video>>> callbacks;
        synchronized (LOCK) {
            sRestorePending.remove(sectionId);
            callbacks = sRestoreCallbacks.remove(sectionId);
            if (restored == null || restored.isEmpty()
                    || sGeneration != gen
                    || sSectionPutGeneration.getOrDefault(sectionId, 0L) != putGen
                    || sSnapshots.containsKey(sectionId)) {
                return;
            }
            sSnapshots.put(sectionId, restored);
            sFromLastSession.add(sectionId);
            Log.d(TAG, "Restored %s videos from disk for section %s", restored.size(), sectionId);
        }
        if (callbacks != null && !callbacks.isEmpty()) {
            MAIN_HANDLER.post(() -> {
                if (generation() != gen) {
                    return;
                }
                for (Consumer<List<Video>> cb : callbacks) {
                    cb.accept(new ArrayList<>(restored));
                }
            });
        }
    }

    /**
     * Persist every in-memory section to disk (called from Browse onStop — once per
     * backgrounding, which is also the last moment before most process deaths).
     * Serialization runs on a background thread; Video field reads are racy in theory but
     * benign (plain strings/ints, and the videos are no longer being mutated by a load).
     */
    private static final java.util.concurrent.ExecutorService DISK_IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "FeedSnapshotIO");
                t.setDaemon(true);
                return t;
            });

    public static void persist() {
        final Context context;
        final long gen;
        final Map<Integer, List<Video>> work = new HashMap<>();
        synchronized (LOCK) {
            context = sAppContext;
            if (context == null) {
                return;
            }
            gen = sGeneration;
            for (Map.Entry<Integer, List<Video>> entry : sSnapshots.entrySet()) {
                List<Video> videos = entry.getValue();
                int count = Math.min(videos.size(), MAX_PERSISTED_PER_SECTION);
                work.put(entry.getKey(), new ArrayList<>(videos.subList(0, count)));
            }
        }
        if (work.isEmpty()) {
            return;
        }
        DISK_IO.execute(() -> {
            for (Map.Entry<Integer, List<Video>> entry : work.entrySet()) {
                synchronized (LOCK) {
                    if (sGeneration != gen) {
                        return;
                    }
                }
                writeSnapshotFile(context, entry.getKey(), entry.getValue());
            }
        });
    }

    /**
     * NEWTUBE(motion): the section's snapshot is the previous session's (restored from disk, not
     * yet refetched). Home shows the loading skeleton over it rather than those cards: they were
     * then replaced by the fresh feed in one cut a moment later, which read as a glitch (owner,
     * 2026-09-30). They stay the fallback when that first load fails.
     */
    public static boolean isFromLastSession(int sectionId) {
        synchronized (LOCK) {
            return sFromLastSession.contains(sectionId);
        }
    }

    /**
     * Releases in-memory snapshot caches under OS memory pressure without deleting persisted disk
     * snapshots (so fallback / cold-start restore stays intact).
     */
    public static void trimMemory(int level) {
        synchronized (LOCK) {
            sSnapshotGroups.clear();
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                sSnapshots.clear();
                return;
            }
            sSnapshots.entrySet().removeIf(
                    e -> e.getKey() != com.liskovsoft.mediaserviceinterfaces.data.MediaGroup.TYPE_HOME);
        }
    }

    /** Drops everything - call when the signed-in account changes (feeds are per-account). */
    public static void clear() {
        final Context context;
        synchronized (LOCK) {
            sGeneration++;
            sSnapshots.clear();
            sFromLastSession.clear();
            sSnapshotGroups.clear();
            sDiskRestoreTried.clear();
            sRestorePending.clear();
            sRestoreCallbacks.clear();
            sSectionPutGeneration.clear();
            context = sAppContext;
        }
        if (context == null) {
            return;
        }
        DISK_IO.execute(() -> {
            File[] files = snapshotDir(context).listFiles();
            if (files != null) {
                for (File file : files) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            }
        });
    }

    private static void writeSnapshotFile(Context context, int sectionId, List<Video> videos) {
        if (context == null || videos.isEmpty()) {
            return;
        }
        File dir = snapshotDir(context);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            return;
        }
        File tmp = new File(dir, sectionId + ".tmp");
        File target = new File(dir, sectionId + ".snap");
        try (Writer out = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            out.write(Helpers.mergeList(videos)); // one Video.toString per item, %AR%-joined
        } catch (IOException | RuntimeException e) {
            Log.d(TAG, "Snapshot write failed for section %s: %s", sectionId, e.getMessage());
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static List<Video> readSnapshotFile(Context context, int sectionId) {
        if (context == null) {
            return null;
        }
        Runnable hook = sBeforeDiskReadForTest;
        if (hook != null) {
            hook.run();
        }
        java.util.function.IntConsumer sectionHook = sOnSectionReadForTest;
        if (sectionHook != null) {
            sectionHook.accept(sectionId);
        }
        File file = new File(snapshotDir(context), sectionId + ".snap");
        if (!file.isFile()) {
            return null;
        }
        try {
            byte[] raw = new byte[(int) file.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                int off = 0;
                while (off < raw.length) {
                    int read = in.read(raw, off, raw.length - off);
                    if (read < 0) {
                        break;
                    }
                    off += read;
                }
            }
            String content = new String(raw, StandardCharsets.UTF_8);
            List<Video> result = new ArrayList<>();
            for (String spec : Helpers.splitArray(content)) {
                Video video = Video.fromString(spec);
                // Feed cards are videos/playlists/channels; an all-null husk means corruption.
                if (video != null && (video.videoId != null || video.playlistId != null || video.channelId != null)) {
                    result.add(video);
                }
            }
            return result;
        } catch (IOException | RuntimeException e) {
            Log.d(TAG, "Snapshot read failed for section %s: %s", sectionId, e.getMessage());
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return null;
        }
    }

    private static File snapshotDir(Context context) {
        return new File(context.getFilesDir(), SNAPSHOT_DIR);
    }

    @androidx.annotation.VisibleForTesting
    static void flushDiskIoForTest() {
        try {
            DISK_IO.submit(() -> { }).get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
