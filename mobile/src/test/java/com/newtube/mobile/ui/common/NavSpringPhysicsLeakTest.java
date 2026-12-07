package com.newtube.mobile.ui.common;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.app.Activity;
import android.app.Application;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.ref.WeakReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class NavSpringPhysicsLeakTest {

    @Test
    public void detachedItemAndIconAreGarbageCollectable() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = controller.get();
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);

        WeakReference<View>[] refs = attachAndDetach(activity, root);
        WeakReference<View> itemRef = refs[0];
        WeakReference<View> iconRef = refs[1];

        Shadows.shadowOf(Looper.getMainLooper()).idle();
        for (int i = 0; i < 10 && (itemRef.get() != null || iconRef.get() != null); i++) {
            System.gc();
            System.runFinalization();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        controller.pause().stop().destroy();

        assertNull("Detached itemView should be garbage-collectable", itemRef.get());
        assertNull("Detached iconView should be garbage-collectable", iconRef.get());
    }

    @SuppressWarnings("unchecked")
    private static WeakReference<View>[] attachAndDetach(Activity activity, FrameLayout root) {
        FrameLayout itemView = new FrameLayout(activity);
        ImageView iconView = new ImageView(activity);
        itemView.addView(iconView);
        root.addView(itemView);

        NavSpringPhysics.attachToItem(itemView);
        NavSpringPhysics.setItemPressed(itemView, true);
        root.removeView(itemView);
        return new WeakReference[]{new WeakReference<>(itemView), new WeakReference<>(iconView)};
    }

    @Test
    public void detachCancelsRunningScaleAnimations() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = controller.get();
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);

        FrameLayout itemView = new FrameLayout(activity);
        ImageView iconView = new ImageView(activity);
        itemView.addView(iconView);
        root.addView(itemView);

        NavSpringPhysics.attachToItem(itemView);
        NavSpringPhysics.setItemPressed(itemView, true);
        NavSpringPhysics.SpringPair pair = NavSpringPhysics.getPairForTest(itemView);
        assertNotNull(pair);

        root.removeView(itemView);

        assertFalse(pair.scaleX.isRunning());
        assertFalse(pair.scaleY.isRunning());
        controller.pause().stop().destroy();
    }

    @Test
    public void repeatedAttachmentReusesSpringPair() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = controller.get();
        FrameLayout itemView = new FrameLayout(activity);
        ImageView iconView = new ImageView(activity);
        itemView.addView(iconView);

        NavSpringPhysics.attachToItem(itemView);
        NavSpringPhysics.SpringPair first = NavSpringPhysics.getPairForTest(itemView);

        NavSpringPhysics.attachToItem(itemView);
        NavSpringPhysics.SpringPair second = NavSpringPhysics.getPairForTest(itemView);

        assertNotNull(first);
        assertSame(first, second);
        controller.pause().stop().destroy();
    }
}
