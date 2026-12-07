package com.newtube.mobile.ui.playback;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.app.Application;
import android.content.Intent;
import android.os.IBinder;
import android.os.Looper;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.ref.WeakReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobilePlaybackServiceLeakTest {

    @Test
    public void onDestroyClearsBinderAndAllowsServiceGcWhileBinderHeld() {
        // Hold strong reference to LocalBinder (simulating native Binder JNI global ref)
        MobilePlaybackService.LocalBinder[] heldBinder = new MobilePlaybackService.LocalBinder[1];
        WeakReference<MobilePlaybackService> serviceRef = bindAndDestroy(heldBinder);

        assertNotNull(heldBinder[0]);
        assertNull("onDestroy() must clear LocalBinder service reference", heldBinder[0].getService());

        Shadows.shadowOf(Looper.getMainLooper()).idle();
        for (int i = 0; i < 10 && serviceRef.get() != null; i++) {
            System.gc();
            System.runFinalization();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        assertNull("Destroyed MobilePlaybackService must be garbage-collectable even if LocalBinder is held",
                serviceRef.get());
    }

    private static WeakReference<MobilePlaybackService> bindAndDestroy(
            MobilePlaybackService.LocalBinder[] outBinder) {
        ServiceController<MobilePlaybackService> controller =
                Robolectric.buildService(MobilePlaybackService.class).create();
        MobilePlaybackService service = controller.get();
        IBinder binder = controller.bind().get() != null
                ? service.onBind(new Intent()) : null;
        MobilePlaybackService.LocalBinder localBinder = (MobilePlaybackService.LocalBinder) binder;
        assertNotNull(localBinder);
        assertSame(service, localBinder.getService());
        outBinder[0] = localBinder;

        WeakReference<MobilePlaybackService> ref = new WeakReference<>(service);
        controller.unbind().destroy();
        return ref;
    }

    @Test
    public void rebindBeforeDestroyReturnsLiveService() {
        ServiceController<MobilePlaybackService> controller =
                Robolectric.buildService(MobilePlaybackService.class).create();
        MobilePlaybackService service = controller.get();
        MobilePlaybackService.LocalBinder binder =
                (MobilePlaybackService.LocalBinder) service.onBind(new Intent());

        assertSame(service, binder.getService());
        controller.unbind();
        // Before onDestroy, rebind must still return the live Service instance
        MobilePlaybackService.LocalBinder rebound =
                (MobilePlaybackService.LocalBinder) service.onBind(new Intent());
        assertSame(binder, rebound);
        assertSame(service, rebound.getService());

        controller.destroy();
        assertNull(rebound.getService());
    }
}
