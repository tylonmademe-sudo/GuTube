package com.newtube.mobile.ui.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.os.Looper;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.VideoGroup;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** A section repainted within its TTL is the current content: all of it, not its first 120 cards. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class FeedCacheTest {
    private static final int SECTION = 0; // Home

    @After
    public void tearDown() {
        FeedCache.sBeforeDiskReadForTest = null;
        FeedCache.sOnSectionReadForTest = null;
        FeedCache.clear();
        FeedCache.flushDiskIoForTest();
    }

    @Test
    public void aDeepFeedIsRepaintedWhole() {
        List<Video> grid = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            Video video = new Video();
            video.videoId = "v" + i;
            grid.add(video);
        }

        FeedCache.put(SECTION, grid);
        List<Video> repainted = FeedCache.get(SECTION);

        assertEquals(300, repainted.size());
        assertSame("the same cards, in order", grid.get(299), repainted.get(299));
    }

    @Test
    public void theSnapshotIsACopy() {
        List<Video> grid = new ArrayList<>();
        Video video = new Video();
        video.videoId = "a";
        grid.add(video);

        FeedCache.put(SECTION, grid);
        grid.clear(); // the grid moves on (a refresh clears it)

        assertEquals(1, FeedCache.get(SECTION).size());
    }

    @Test
    public void everyShelfOfTheSnapshotStaysReachable() {
        // Video.group is a WeakReference: the snapshot pins the groups so a repainted grid can still
        // be continued. Two shelves, interleaved as the grid shows them.
        List<Video> shelfA = new ArrayList<>();
        List<Video> shelfB = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Video a = new Video();
            a.videoId = "a" + i;
            shelfA.add(a);
            Video b = new Video();
            b.videoId = "b" + i;
            shelfB.add(b);
        }
        VideoGroup groupA = VideoGroup.from(shelfA);
        VideoGroup groupB = VideoGroup.from(shelfB);
        List<Video> grid = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            grid.add(shelfA.get(i));
            grid.add(shelfB.get(i));
        }

        FeedCache.put(SECTION, grid);

        List<Video> repainted = FeedCache.get(SECTION);
        assertSame(groupA, repainted.get(4).getGroup());
        assertSame(groupB, repainted.get(5).getGroup());
    }

    @Test
    public void coldStartRestoreRunsOffMainThreadAndPreservesSnapshotFormat() {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        Video v = new Video();
        v.videoId = "cold_v1";
        v.title = "Cold Start Video";
        FeedCache.put(SECTION, Collections.singletonList(v));
        FeedCache.persist();
        FeedCache.flushDiskIoForTest();

        File snapFile = new File(new File(app.getFilesDir(), "feed_snapshots"), SECTION + ".snap");
        assertTrue("persist() should write .snap file", snapFile.isFile());

        // Simulate fresh process memory state while keeping persisted .snap on disk
        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        assertNull(FeedCache.get(SECTION));

        AtomicReference<String> readThreadName = new AtomicReference<>();
        FeedCache.sBeforeDiskReadForTest = () -> readThreadName.set(Thread.currentThread().getName());

        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        assertEquals("FeedSnapshotIO", readThreadName.get());
        assertNotEquals(Thread.currentThread().getName(), readThreadName.get());
        List<Video> restored = FeedCache.getOrRestore(SECTION);
        assertNotNull(restored);
        assertEquals(1, restored.size());
        assertEquals("cold_v1", restored.get(0).videoId);
        assertTrue(FeedCache.isFromLastSession(SECTION));
    }

    @Test
    public void clearInvalidatesInFlightDiskRestore() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        Video oldVideo = new Video();
        oldVideo.videoId = "old_acct_v1";
        FeedCache.put(SECTION, Collections.singletonList(oldVideo));
        FeedCache.persist();
        FeedCache.flushDiskIoForTest();

        // Clear in-memory only via trimMemory, then pause DISK_IO right before reading
        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        CountDownLatch readStarted = new CountDownLatch(1);
        CountDownLatch allowReadFinish = new CountDownLatch(1);
        FeedCache.sBeforeDiskReadForTest = () -> {
            readStarted.countDown();
            try {
                assertTrue(allowReadFinish.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        FeedCache.init(app);
        assertTrue("Prewarm should reach disk read", readStarted.await(5, TimeUnit.SECONDS));

        // Account switch while disk read is in flight
        FeedCache.clear();
        allowReadFinish.countDown();
        FeedCache.flushDiskIoForTest();

        assertNull("In-flight restore before clear() must not repopulate cache", FeedCache.get(SECTION));
        assertNull(FeedCache.getOrRestore(SECTION));
        assertFalse(FeedCache.isFromLastSession(SECTION));
    }

    @Test
    public void putWinsOverOlderInFlightDiskRestore() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        Video stale = new Video();
        stale.videoId = "stale_disk_v1";
        FeedCache.put(SECTION, Collections.singletonList(stale));
        FeedCache.persist();
        FeedCache.flushDiskIoForTest();

        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        CountDownLatch readStarted = new CountDownLatch(1);
        CountDownLatch allowReadFinish = new CountDownLatch(1);
        FeedCache.sBeforeDiskReadForTest = () -> {
            readStarted.countDown();
            try {
                assertTrue(allowReadFinish.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        FeedCache.init(app);
        assertTrue(readStarted.await(5, TimeUnit.SECONDS));

        Video fresh = new Video();
        fresh.videoId = "fresh_put_v2";
        FeedCache.put(SECTION, Collections.singletonList(fresh));
        allowReadFinish.countDown();
        FeedCache.flushDiskIoForTest();

        List<Video> current = FeedCache.get(SECTION);
        assertNotNull(current);
        assertEquals(1, current.size());
        assertEquals("fresh_put_v2", current.get(0).videoId);
        assertFalse(FeedCache.isFromLastSession(SECTION));
    }

    @Test
    public void multipleRestoreRequestsForSameSectionReadDiskOnlyOnce() {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        AtomicInteger diskReads = new AtomicInteger();
        FeedCache.sBeforeDiskReadForTest = diskReads::incrementAndGet;

        int uncachedSection = 42;
        assertNull(FeedCache.getOrRestore(uncachedSection));
        assertNull(FeedCache.getOrRestore(uncachedSection));
        assertNull(FeedCache.getOrRestore(uncachedSection));
        FeedCache.flushDiskIoForTest();

        assertEquals("Duplicate getOrRestore misses should schedule at most one disk read", 1, diskReads.get());
    }

    @Test
    public void concurrentOperationsDoNotDeadlockOrThrow() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int workerId = t;
            futures.add(pool.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 25; i++) {
                    int sec = (workerId + i) % 3;
                    Video v = new Video();
                    v.videoId = "w" + workerId + "_" + i;
                    FeedCache.put(sec, Collections.singletonList(v));
                    FeedCache.getOrRestore(sec);
                    if (i % 5 == 0) {
                        FeedCache.persist();
                    }
                    if (i % 11 == 0) {
                        FeedCache.clear();
                    }
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        FeedCache.flushDiskIoForTest();
    }

    @Test
    public void callbackRunsOnMainThreadAndMultipleCallbacksFireOnceWithoutDuplicateReads() {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        int section = 77;
        Video v = new Video();
        v.videoId = "cb_v1";
        FeedCache.put(section, Collections.singletonList(v));
        FeedCache.persist();
        FeedCache.flushDiskIoForTest();

        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        CountDownLatch allowRead = new CountDownLatch(1);
        AtomicInteger diskReads = new AtomicInteger();
        FeedCache.sBeforeDiskReadForTest = () -> {
            diskReads.incrementAndGet();
            try {
                assertTrue(allowRead.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        AtomicInteger cb1Count = new AtomicInteger();
        AtomicInteger cb2Count = new AtomicInteger();
        AtomicReference<Thread> cbThread = new AtomicReference<>();

        assertNull(FeedCache.getOrRestore(section, list -> {
            cb1Count.incrementAndGet();
            cbThread.set(Thread.currentThread());
            assertEquals(1, list.size());
        }));
        assertNull(FeedCache.getOrRestore(section, list -> {
            cb2Count.incrementAndGet();
            assertEquals(1, list.size());
        }));

        allowRead.countDown();
        FeedCache.flushDiskIoForTest();
        ShadowLooper.idleMainLooper();

        assertEquals(1, diskReads.get());
        assertEquals(1, cb1Count.get());
        assertEquals(1, cb2Count.get());
        assertSame(Looper.getMainLooper().getThread(), cbThread.get());
    }

    @Test
    public void callbackDoesNotRunAfterClearInvalidatesRestore() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        int section = 78;
        Video v = new Video();
        v.videoId = "cb_clear_v1";
        FeedCache.put(section, Collections.singletonList(v));
        FeedCache.persist();
        FeedCache.flushDiskIoForTest();

        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        CountDownLatch readStarted = new CountDownLatch(1);
        CountDownLatch allowRead = new CountDownLatch(1);
        FeedCache.sBeforeDiskReadForTest = () -> {
            readStarted.countDown();
            try {
                assertTrue(allowRead.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        AtomicInteger cbCount = new AtomicInteger();
        assertNull(FeedCache.getOrRestore(section, list -> cbCount.incrementAndGet()));
        assertTrue(readStarted.await(5, TimeUnit.SECONDS));

        FeedCache.clear();
        allowRead.countDown();
        FeedCache.flushDiskIoForTest();
        ShadowLooper.idleMainLooper();

        assertEquals("Stale callback must not execute after clear()", 0, cbCount.get());
    }

    @Test
    public void inMemoryHitReturnsSynchronouslyWithoutCallback() {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        Video v = new Video();
        v.videoId = "mem_v1";
        FeedCache.put(SECTION, Collections.singletonList(v));

        AtomicBoolean cbInvoked = new AtomicBoolean(false);
        List<Video> hit = FeedCache.getOrRestore(SECTION, list -> cbInvoked.set(true));

        assertNotNull(hit);
        assertEquals(1, hit.size());
        assertEquals("mem_v1", hit.get(0).videoId);
        ShadowLooper.idleMainLooper();
        assertFalse(cbInvoked.get());
    }

    @Test
    public void homeSnapshotIsPrewarmedBeforeOtherSections() {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        Video other = new Video();
        other.videoId = "sub_v1";
        FeedCache.put(MediaGroup.TYPE_SUBSCRIPTIONS, Collections.singletonList(other));
        Video home = new Video();
        home.videoId = "home_v1";
        FeedCache.put(MediaGroup.TYPE_HOME, Collections.singletonList(home));
        FeedCache.persist();
        FeedCache.flushDiskIoForTest();

        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
        List<Integer> readOrder = Collections.synchronizedList(new ArrayList<>());
        FeedCache.sOnSectionReadForTest = readOrder::add;

        FeedCache.init(app);
        FeedCache.flushDiskIoForTest();

        assertFalse(readOrder.isEmpty());
        assertEquals(Integer.valueOf(MediaGroup.TYPE_HOME), readOrder.get(0));
        assertTrue(readOrder.containsAll(Arrays.asList(MediaGroup.TYPE_HOME, MediaGroup.TYPE_SUBSCRIPTIONS)));
    }
}
