package com.newtube.mobile.ui.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Rect;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.newtube.mobile.ui.common.TouchDelegateGroup;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class PlayerTouchTargetTest {

    @Test
    public void expandsSmallControlsWithoutOverlappingAdjacentSiblings() {
        ActivityController<Activity> controller =
                Robolectric.buildActivity(Activity.class).create().start().resume().visible();
        Context context = controller.get();
        FrameLayout host = new FrameLayout(context);
        controller.get().setContentView(host);
        LinearLayout optionsRow = new LinearLayout(context);
        optionsRow.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams rowLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = 20;
        rowLp.leftMargin = 20;
        host.addView(optionsRow, rowLp);

        View cast = new View(context);
        cast.setClickable(true);
        View subtitles = new View(context);
        subtitles.setClickable(true);
        View more = new View(context);
        more.setClickable(true);

        optionsRow.addView(cast, new LinearLayout.LayoutParams(40, 40));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(40, 40);
        subLp.leftMargin = 6; // portrait 6dp gap
        optionsRow.addView(subtitles, subLp);
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(40, 40);
        moreLp.leftMargin = 6;
        optionsRow.addView(more, moreLp);

        layoutHost(host, 400, 200);

        TouchDelegateGroup group = new TouchDelegateGroup(host);
        group.updateTargets(48, cast, subtitles, more);

        Rect castRect = group.getBoundsFor(cast);
        Rect subRect = group.getBoundsFor(subtitles);
        Rect moreRect = group.getBoundsFor(more);
        assertNotNull(castRect);
        assertNotNull(subRect);
        assertNotNull(moreRect);

        // Full 48px vertical expansion, non-overlapping horizontal expansion clamped at midpoint
        assertEquals(48, castRect.height());
        assertEquals(48, subRect.height());
        assertEquals(48, moreRect.height());
        assertFalse(Rect.intersects(castRect, subRect));
        assertFalse(Rect.intersects(subRect, moreRect));

        // Tap 3px above subtitles' visual bounds hits subtitles via TouchDelegateGroup
        AtomicInteger subClicks = new AtomicInteger();
        subtitles.setOnClickListener(v -> subClicks.incrementAndGet());
        float hitX = subRect.centerX();
        float hitY = subRect.top + 1f;
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, hitX, hitY, 0);
        MotionEvent up = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, hitX, hitY, 0);
        assertTrue(group.onTouchEvent(down));
        assertTrue(group.onTouchEvent(up));
        down.recycle();
        up.recycle();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, subClicks.get());

        // Switch to landscape 12dp gap -> full 48x48 expansion on repeated layout update
        subLp.leftMargin = 12;
        moreLp.leftMargin = 12;
        optionsRow.requestLayout();
        layoutHost(host, 800, 400);
        group.updateTargets(48, cast, subtitles, more);

        Rect landCast = group.getBoundsFor(cast);
        Rect landSub = group.getBoundsFor(subtitles);
        assertNotNull(landCast);
        assertNotNull(landSub);
        assertEquals(48, landCast.width());
        assertEquals(48, landSub.width());
        assertFalse(Rect.intersects(landCast, landSub));

        group.clear();
        MotionEvent afterClear = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, hitX, hitY, 0);
        assertFalse(group.onTouchEvent(afterClear));
        afterClear.recycle();
    }

    private static void layoutHost(FrameLayout host, int width, int height) {
        host.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, width, height);
    }
}
