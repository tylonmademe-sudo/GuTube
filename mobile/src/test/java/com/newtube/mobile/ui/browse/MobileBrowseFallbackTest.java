package com.newtube.mobile.ui.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.work.Configuration;
import androidx.work.WorkManager;

import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.newtube.mobile.ui.common.FeedCache;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobileBrowseFallbackTest {

    @After
    public void tearDown() throws Exception {
        FeedCache.clear();
        Method flush = FeedCache.class.getDeclaredMethod("flushDiskIoForTest");
        flush.setAccessible(true);
        flush.invoke(null);
    }

    @Test
    public void browseActivityRejectsStaleSectionOrStaleContentAndUsesOfflineFallback() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        FeedCache.init(app);
        Method flush = FeedCache.class.getDeclaredMethod("flushDiskIoForTest");
        flush.setAccessible(true);
        flush.invoke(null);

        Video home = new Video();
        home.videoId = "offline_home_1";
        home.title = "Offline Home";
        FeedCache.put(MediaGroup.TYPE_HOME, Collections.singletonList(home));
        FeedCache.persist();
        flush.invoke(null);
        FeedCache.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);

        FeedCache.init(app);
        flush.invoke(null);
        List<Video> restored = FeedCache.getOrRestore(MediaGroup.TYPE_HOME);
        assertNotNull(restored);
        assertTrue(FeedCache.isFromLastSession(MediaGroup.TYPE_HOME));

        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(app, new Configuration.Builder().build());
        }
        MobileBrowseActivity activity = Robolectric.buildActivity(MobileBrowseActivity.class).create().get();
        try {
            Field sectionField = MobileBrowseActivity.class.getDeclaredField("mCurrentSectionId");
            sectionField.setAccessible(true);
            sectionField.setInt(activity, MediaGroup.TYPE_HOME);

            Field fallbackField = MobileBrowseActivity.class.getDeclaredField("mLastSessionFallback");
            fallbackField.setAccessible(true);

            Field videosField = MobileBrowseActivity.class.getDeclaredField("mCurrentVideos");
            videosField.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<Video> currentVideos = (List<Video>) videosField.get(activity);
            fallbackField.set(activity, null);
            currentVideos.clear();

            long gen = FeedCache.generation();
            // Stale section ignored
            activity.onAsyncSnapshotRestored(MediaGroup.TYPE_SUBSCRIPTIONS, gen, restored);
            assertNull(fallbackField.get(activity));

            // Stale generation ignored
            activity.onAsyncSnapshotRestored(MediaGroup.TYPE_HOME, gen - 1, restored);
            assertNull(fallbackField.get(activity));

            // Already-populated grid ignored
            currentVideos.add(home);
            activity.onAsyncSnapshotRestored(MediaGroup.TYPE_HOME, gen, restored);
            assertNull(fallbackField.get(activity));
            currentVideos.clear();

            // Valid offline fallback accepted, then consumed by showError()
            activity.onAsyncSnapshotRestored(MediaGroup.TYPE_HOME, gen, restored);
            assertNotNull(fallbackField.get(activity));

            activity.showError(null);
            ShadowLooper.idleMainLooper();

            assertNull(fallbackField.get(activity));
            assertEquals(1, currentVideos.size());
            assertEquals("offline_home_1", currentVideos.get(0).videoId);
        } finally {
            activity.finish();
        }
    }
}
