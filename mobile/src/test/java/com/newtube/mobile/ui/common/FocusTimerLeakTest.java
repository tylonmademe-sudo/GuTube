package com.newtube.mobile.ui.common;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Looper;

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

import java.lang.ref.WeakReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class FocusTimerLeakTest {

    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        FocusTimer.resetForTest();
        app.getSharedPreferences("gutube_app", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        FocusTimer.resetForTest();
    }

    @Test
    public void resumeThenDestroyWithoutPauseClearsAndAllowsGc() {
        FocusTimer.install(app);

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
        assertSame(activity, FocusTimer.resumedForTest());
        WeakReference<Activity> ref = new WeakReference<>(activity);

        controller.destroy();
        assertNull("onActivityDestroyed must clear sResumed", FocusTimer.resumedForTest());
        return ref;
    }

    @Test
    public void repeatedInstallIsIdempotentAndIgnoresFinishingActivity() {
        FocusTimer.install(app);
        FocusTimer.install(app);

        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class)
                .create().start().resume();
        Activity activity = controller.get();
        activity.finish();

        // Set due timer in past and trigger resume/fire path safely without crashing
        app.getSharedPreferences("gutube_app", Context.MODE_PRIVATE).edit()
                .putLong("focus_end", System.currentTimeMillis() - 1_000L)
                .commit();
        controller.resume();
        controller.pause().stop().destroy();
        assertNull(FocusTimer.resumedForTest());
    }
}
