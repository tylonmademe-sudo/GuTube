package com.newtube.mobile.ui.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.os.PowerManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowPowerManager;

import java.lang.ref.WeakReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class BatterySaverLeakTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        BatterySaver.resetForTest();
        app.getSharedPreferences("gutube_app", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        BatterySaver.resetForTest();
    }

    @Test
    public void resumeThenDestroyWithoutPauseClearsAndAllowsGc() {
        BatterySaver.install(app);

        WeakReference<Activity> activityRef = launchResumeAndDestroy();

        Shadows.shadowOf(Looper.getMainLooper()).idle();
        for (int i = 0; i < 10 && activityRef.get() != null; i++) {
            System.gc();
            System.runFinalization();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertNull("Destroyed Activity must be garbage-collectable", activityRef.get());
    }

    private static WeakReference<Activity> launchResumeAndDestroy() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class)
                .create().start().resume();
        Activity activity = controller.get();
        assertSame(activity, BatterySaver.resumedForTest());
        WeakReference<Activity> ref = new WeakReference<>(activity);

        // Simulate destroy without pause clearing sResumed
        controller.destroy();
        assertNull("onActivityDestroyed must clear sResumed", BatterySaver.resumedForTest());
        return ref;
    }

    @Test
    public void repeatedInstallRegistersReceiverOnce() {
        ShadowApplication shadowApp = Shadows.shadowOf(app);
        int before = shadowApp.getRegisteredReceivers().size();

        BatterySaver.install(app);
        BatterySaver.install(app);
        BatterySaver.install(app);

        int added = shadowApp.getRegisteredReceivers().size() - before;
        assertEquals("Repeated install() must register only one receiver", 1, added);
    }

    @Test
    public void receiverIgnoresFinishingActivity() {
        BatterySaver.install(app);

        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class)
                .create().start().resume();
        Activity activity = controller.get();
        activity.finish();

        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        ShadowPowerManager shadowPm = Shadows.shadowOf(pm);
        shadowPm.setIsPowerSaveMode(true);

        app.sendBroadcast(new Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));

        boolean asked = app.getSharedPreferences("gutube_app", Context.MODE_PRIVATE)
                .getBoolean("battery_saver_asked", false);
        assertFalse("Finishing Activity must not be used for askOnce prompt", asked);

        controller.pause().stop().destroy();
    }
}
