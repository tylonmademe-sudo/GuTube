package com.newtube.mobile.ui.browse;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Looper;

import androidx.work.Configuration;
import androidx.work.WorkManager;

import com.newtube.mobile.LaunchMilestones;
import com.newtube.mobile.notify.NotificationHelper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobileBrowseStartupDeferTest {

    private static void resetLaunchMilestones() throws Exception {
        Method m = LaunchMilestones.class.getDeclaredMethod("resetForTest");
        m.setAccessible(true);
        m.invoke(null);
    }

    private static void fireFirstFrame(String name) throws Exception {
        Method m = LaunchMilestones.class.getDeclaredMethod("onFirstFrame", String.class);
        m.setAccessible(true);
        m.invoke(null, name);
    }

    @Before
    public void setUp() throws Exception {
        resetLaunchMilestones();
        MobileBrowseActivity.resetStartupNotificationsForTest();
        Application app = RuntimeEnvironment.getApplication();
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(app, new Configuration.Builder().build());
        }
    }

    @After
    public void tearDown() throws Exception {
        resetLaunchMilestones();
        MobileBrowseActivity.resetStartupNotificationsForTest();
    }

    @Test
    public void notificationWorkRunsOnlyAfterFirstFrameAndOnceAcrossRecreation() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);

        ActivityController<MobileBrowseActivity> firstController =
                Robolectric.buildActivity(MobileBrowseActivity.class).create().start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        // Before first-frame milestone: channels and worker scheduling must not have run.
        Field scheduledField = MobileBrowseActivity.class.getDeclaredField("sStartupNotificationsScheduled");
        scheduledField.setAccessible(true);
        assertFalse((Boolean) scheduledField.get(null));
        assertTrue(nm.getNotificationChannel(NotificationHelper.CHANNEL_CHANNEL_ACTIVITY) == null);

        // Trigger first-frame milestone -> runs channels + worker scheduling.
        fireFirstFrame("MobileBrowseActivity");
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue((Boolean) scheduledField.get(null));
        assertTrue(nm.getNotificationChannel(NotificationHelper.CHANNEL_CHANNEL_ACTIVITY) != null);

        // Recreate Activity -> must not schedule again.
        firstController.pause().stop().destroy();
        nm.deleteNotificationChannel(NotificationHelper.CHANNEL_CHANNEL_ACTIVITY);

        ActivityController<MobileBrowseActivity> recreatedController =
                Robolectric.buildActivity(MobileBrowseActivity.class).create().start().resume();
        shadowOf(Looper.getMainLooper()).idle();

        // If recreated onCreate re-ran notification setup, the deleted channel would be recreated.
        assertTrue(nm.getNotificationChannel(NotificationHelper.CHANNEL_CHANNEL_ACTIVITY) == null);

        recreatedController.pause().stop().destroy();
    }
}
