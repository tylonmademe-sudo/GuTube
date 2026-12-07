package com.newtube.mobile.ui.meetune;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MeeTuneWave2CTest {

    private static void flushExecutor(ExecutorService exec) throws Exception {
        Future<?> f = exec.submit(() -> { });
        f.get(5, TimeUnit.SECONDS);
    }

    private static Bitmap solidBitmap(int color) {
        Bitmap bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(color);
        return bmp;
    }

    private static Drawable countingColorDrawable(int color, AtomicInteger drawCalls) {
        return new Drawable() {
            private final android.graphics.Paint mPaint = new android.graphics.Paint();
            @Override
            public void draw(@NonNull Canvas canvas) {
                drawCalls.incrementAndGet();
                mPaint.setColor(color);
                canvas.drawRect(getBounds(), mPaint);
            }

            @Override public void setAlpha(int alpha) { }
            @Override public void setColorFilter(@Nullable ColorFilter colorFilter) { }
            @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.OPAQUE; }
            @Override public int getIntrinsicWidth() { return 48; }
            @Override public int getIntrinsicHeight() { return 48; }
        };
    }

    @Test
    public void flexCarouselSamplesOffMainRejectsStaleResultsAndNeverRecyclesGlideBitmap() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_NewTube);
        try {
            FlexCarouselView carousel = new FlexCarouselView(activity);
            ((android.view.ViewGroup) activity.findViewById(android.R.id.content)).addView(carousel);
            Field stageField = FlexCarouselView.class.getDeclaredField("mStage");
            stageField.setAccessible(true);
            View stage = (View) stageField.get(carousel);

            Field execField = stage.getClass().getDeclaredField("REFLECTION_EXEC");
            execField.setAccessible(true);
            ExecutorService exec = (ExecutorService) execField.get(null);

            Field slotsField = stage.getClass().getDeclaredField("mSlots");
            slotsField.setAccessible(true);
            Field genField = stage.getClass().getDeclaredField("mBindGeneration");
            genField.setAccessible(true);

            MusicApi.Item item1 = new MusicApi.Item();
            item1.title = "Track 1";
            item1.art = "https://example.invalid/1.jpg";
            carousel.bind(Collections.singletonList(item1), null);

            @SuppressWarnings("unchecked")
            List<Object> slots = (List<Object>) slotsField.get(stage);
            Object slot1 = slots.get(0);
            Field bmpField = slot1.getClass().getDeclaredField("bitmap");
            bmpField.setAccessible(true);
            Field reflField = slot1.getClass().getDeclaredField("reflectionBitmap");
            reflField.setAccessible(true);
            Field colorField = slot1.getClass().getDeclaredField("placeholderColor");
            colorField.setAccessible(true);

            Bitmap glideOwned = solidBitmap(Color.rgb(200, 40, 40));
            Method applyMethod = stage.getClass().getDeclaredMethod(
                    "applySlotBitmap", slot1.getClass(), Bitmap.class, long.class, MusicApi.Item.class);
            applyMethod.setAccessible(true);

            long gen1 = genField.getLong(stage);
            applyMethod.invoke(stage, slot1, glideOwned, gen1, item1);
            // Before background finishes, main thread kept neutral placeholder
            assertEquals(0xFF1A1A1A, colorField.getInt(slot1));

            flushExecutor(exec);
            ShadowLooper.idleMainLooper();

            assertNotEquals(0xFF1A1A1A, colorField.getInt(slot1));
            assertNotNull(reflField.get(slot1));

            // Pause background worker while rebinding with setItems() -> stale job must not update slot1
            CountDownLatch pauseExec = new CountDownLatch(1);
            CountDownLatch releaseExec = new CountDownLatch(1);
            exec.execute(() -> {
                pauseExec.countDown();
                try {
                    assertTrue(releaseExec.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(pauseExec.await(5, TimeUnit.SECONDS));

            colorField.setInt(slot1, 0xFF1A1A1A);
            reflField.set(slot1, null);
            applyMethod.invoke(stage, slot1, glideOwned, gen1, item1);

            MusicApi.Item item2 = new MusicApi.Item();
            item2.title = "Track 2";
            carousel.bind(Collections.singletonList(item2), null);
            releaseExec.countDown();
            flushExecutor(exec);
            ShadowLooper.idleMainLooper();

            assertEquals("Stale slot1 color must not update after setItems", 0xFF1A1A1A, colorField.getInt(slot1));
            assertNull("Stale slot1 reflection must not attach after setItems", reflField.get(slot1));
            assertFalse("Glide-owned bitmap must never be recycled", glideOwned.isRecycled());

            // Detach must also reject stale results
            Method detachMethod = View.class.getDeclaredMethod("onDetachedFromWindow");
            detachMethod.setAccessible(true);
            detachMethod.invoke(stage);
            assertFalse("Glide-owned bitmap must remain unrecycled after detach", glideOwned.isRecycled());
        } finally {
            activity.finish();
        }
    }

    @Test
    public void coverGlowDispatchesNonBitmapDrawableOnceAndRejectsRecycledBitmap() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        try {
            RecyclerView rv = new RecyclerView(activity);
            rv.setLayoutManager(new LinearLayoutManager(activity));
            CoverGlow.attach(rv);
            CoverGlow glow = (CoverGlow) rv.getItemDecorationAt(0);

            Field accentsField = CoverGlow.class.getDeclaredField("ACCENTS");
            accentsField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<Drawable, Integer> accents = (Map<Drawable, Integer>) accentsField.get(null);

            AtomicInteger drawCalls = new AtomicInteger();
            Drawable nonBitmap = countingColorDrawable(Color.rgb(220, 40, 40), drawCalls);
            ImageView art = new ImageView(activity);
            art.setId(R.id.meetune_art);
            art.setImageDrawable(nonBitmap);

            Method glowMethod = CoverGlow.class.getDeclaredMethod(
                    "glow", Canvas.class, RecyclerView.class, ImageView.class);
            glowMethod.setAccessible(true);

            // Hold ACCENT_EXEC so we can observe pending state and repeated-draw deduplication
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CoverGlow.ACCENT_EXEC.execute(() -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            Canvas canvas = new Canvas();
            glowMethod.invoke(glow, canvas, rv, art);
            assertEquals("Snapshot draws once for non-BitmapDrawable", 1, drawCalls.get());
            assertEquals("Pending entry defaults to 0xFFF2F2F2", Integer.valueOf(0xFFF2F2F2), accents.get(nonBitmap));

            // Second draw while pending must NOT snapshot/enqueue duplicate work
            glowMethod.invoke(glow, canvas, rv, art);
            assertEquals(1, drawCalls.get());

            release.countDown();
            flushExecutor(CoverGlow.ACCENT_EXEC);

            Integer computed = accents.get(nonBitmap);
            assertNotNull(computed);
            assertNotEquals("Completed accent must replace pending default", Integer.valueOf(0xFFF2F2F2), computed);

            // Recycled BitmapDrawable must be safely rejected without leaving pending entry
            Bitmap recycled = solidBitmap(Color.BLUE);
            recycled.recycle();
            BitmapDrawable badDrawable = new BitmapDrawable(activity.getResources(), recycled);
            art.setImageDrawable(badDrawable);
            glowMethod.invoke(glow, canvas, rv, art);
            assertNull(accents.get(badDrawable));
        } finally {
            activity.finish();
        }
    }

    @Test
    public void songPillComputesRingOffMainAndRejectsStaleTrackOrDetachedOverlay() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_NewTube);
        try {
            ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(
                    ExoPlayer.class.getClassLoader(),
                    new Class<?>[] {ExoPlayer.class},
                    (proxy, method, args) -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) return false;
                        if (rt == int.class) return 0;
                        if (rt == long.class) return 0L;
                        if (rt == float.class) return 0f;
                        return null;
                    });

            Class<?> overlayClass = Class.forName("com.newtube.mobile.ui.meetune.MeeTubeSongPill$Overlay");
            Constructor<?> ctor = overlayClass.getDeclaredConstructor(Activity.class, ExoPlayer.class);
            ctor.setAccessible(true);
            FrameLayout overlay = (FrameLayout) ctor.newInstance(activity, player);
            ((FrameLayout) activity.findViewById(android.R.id.content)).addView(overlay);

            Field videoIdField = overlayClass.getDeclaredField("mVideoId");
            videoIdField.setAccessible(true);
            Field ringField = overlayClass.getDeclaredField("mRing");
            ringField.setAccessible(true);
            Object ring = ringField.get(overlay);
            Field ringColorField = ring.getClass().getDeclaredField("mColor");
            ringColorField.setAccessible(true);
            int initialColor = ringColorField.getInt(ring);

            Method updateAccent = overlayClass.getDeclaredMethod(
                    "updateRingAccent", Drawable.class, String.class);
            updateAccent.setAccessible(true);

            // 1. Valid Glide/resolved artwork completion updates ring off-main
            videoIdField.set(overlay, "track_A");
            Drawable redArt = new BitmapDrawable(activity.getResources(), solidBitmap(Color.rgb(220, 30, 30)));
            updateAccent.invoke(overlay, redArt, "track_A");
            assertEquals("Must not compute synchronously on main", initialColor, ringColorField.getInt(ring));

            flushExecutor(CoverGlow.ACCENT_EXEC);
            ShadowLooper.idleMainLooper();
            int trackAColor = ringColorField.getInt(ring);
            assertNotEquals(initialColor, trackAColor);

            // 2. Old track result cannot overwrite newer track
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CoverGlow.ACCENT_EXEC.execute(() -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            Drawable greenArt = new BitmapDrawable(activity.getResources(), solidBitmap(Color.rgb(30, 220, 30)));
            updateAccent.invoke(overlay, greenArt, "track_A");
            // Track switches to track_B before greenArt finishes
            videoIdField.set(overlay, "track_B");
            release.countDown();
            flushExecutor(CoverGlow.ACCENT_EXEC);
            ShadowLooper.idleMainLooper();
            assertEquals("Stale track_A accent must not overwrite track_B", trackAColor, ringColorField.getInt(ring));

            // 3. Detach invalidates pending accent updates
            CountDownLatch entered2 = new CountDownLatch(1);
            CountDownLatch release2 = new CountDownLatch(1);
            CoverGlow.ACCENT_EXEC.execute(() -> {
                entered2.countDown();
                try {
                    assertTrue(release2.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(entered2.await(5, TimeUnit.SECONDS));

            Drawable blueArt = new BitmapDrawable(activity.getResources(), solidBitmap(Color.rgb(30, 30, 220)));
            updateAccent.invoke(overlay, blueArt, "track_B");
            Method detach = overlayClass.getDeclaredMethod("detach");
            detach.setAccessible(true);
            detach.invoke(overlay);

            release2.countDown();
            flushExecutor(CoverGlow.ACCENT_EXEC);
            ShadowLooper.idleMainLooper();
            assertEquals("Detached overlay must reject pending accent", trackAColor, ringColorField.getInt(ring));
        } finally {
            activity.finish();
        }
    }
}
