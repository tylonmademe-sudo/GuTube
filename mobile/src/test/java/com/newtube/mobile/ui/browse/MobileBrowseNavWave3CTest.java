package com.newtube.mobile.ui.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.os.Looper;
import android.view.Menu;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobileBrowseNavWave3CTest {

    @Test
    public void bottomNavSelectionUpdatesSectionImmediatelyAndRapidSwitchHasNoStaleCallback() throws Exception {
        ActivityController<MobileBrowseActivity> controller =
                Robolectric.buildActivity(MobileBrowseActivity.class).create().start().resume();
        MobileBrowseActivity activity = controller.get();

        BottomNavigationView bottomNav = activity.findViewById(R.id.mobile_bottom_nav);
        assertNotNull(bottomNav);

        Field offsetField = MobileBrowseActivity.class.getDeclaredField("ITEM_ID_OFFSET");
        offsetField.setAccessible(true);
        int offset = offsetField.getInt(null);

        Menu menu = bottomNav.getMenu();
        int tabA = offset + MediaGroup.TYPE_HOME;
        int tabB = offset + MediaGroup.TYPE_SUBSCRIPTIONS;
        if (menu.findItem(tabA) == null) {
            menu.add(0, tabA, 0, "Home");
        }
        if (menu.findItem(tabB) == null) {
            menu.add(0, tabB, 1, "Subscriptions");
        }

        // Select tabA, then immediately switch to tabB in the same frame.
        bottomNav.setSelectedItemId(tabA);
        assertEquals(MediaGroup.TYPE_HOME, getIntField(activity, "mCurrentSectionId"));

        bottomNav.setSelectedItemId(tabB);
        assertEquals(MediaGroup.TYPE_SUBSCRIPTIONS, getIntField(activity, "mCurrentSectionId"));

        // Drain any posted runnables/animations; section must stay on tabB.
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(MediaGroup.TYPE_SUBSCRIPTIONS, getIntField(activity, "mCurrentSectionId"));

        controller.pause().stop().destroy();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void maybeLaunchShortsReturnsEarlyWhenFinishingOrDestroyed() throws Exception {
        ActivityController<MobileBrowseActivity> controller =
                Robolectric.buildActivity(MobileBrowseActivity.class).create().start().resume();
        MobileBrowseActivity activity = controller.get();

        Video shortVideo = new Video();
        shortVideo.videoId = "short_teardown";
        shortVideo.title = "Short";
        shortVideo.isShorts = true;
        shortVideo.markShorts();

        setField(activity, "mShortsLaunchPending", true);
        setField(activity, "mCurrentSectionId", MediaGroup.TYPE_SHORTS);
        setField(activity, "mYouShowing", false);
        setField(activity, "mNavLensGliding", false);
        List<Video> currentVideos = (List<Video>) getField(activity, "mCurrentVideos");
        currentVideos.add(shortVideo);

        activity.finish();
        assertTrue(activity.isFinishing());

        Method maybeLaunchShorts = MobileBrowseActivity.class.getDeclaredMethod("maybeLaunchShorts");
        maybeLaunchShorts.setAccessible(true);
        maybeLaunchShorts.invoke(activity);

        // If maybeLaunchShorts had proceeded past the finishing guard, it would have cleared mShortsLaunchPending.
        assertTrue((Boolean) getField(activity, "mShortsLaunchPending"));

        controller.pause().stop().destroy();
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static int getIntField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
