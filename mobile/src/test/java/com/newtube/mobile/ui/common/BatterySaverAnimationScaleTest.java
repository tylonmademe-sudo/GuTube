package com.newtube.mobile.ui.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.browse.TiltGlassCard;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class BatterySaverAnimationScaleTest {

    @After
    public void restoreScale() {
        Context context = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
    }

    @Test
    public void zeroAnimatorScaleDisablesMotionWithoutFlippingBatterySaverLite() {
        Context context = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        assertFalse(BatterySaver.animationsDisabled(context));
        assertFalse(BatterySaver.lite());

        Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        assertTrue(BatterySaver.animationsDisabled(context));
        assertFalse(BatterySaver.lite());
    }

    @Test
    public void glassSwitchSettlesImmediatelyAtZeroAnimatorScale() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(R.style.Theme_NewTube);
        Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);

        GlassSwitch sw = new GlassSwitch(context);
        FrameLayout root = new FrameLayout(context);
        root.addView(sw, new FrameLayout.LayoutParams(200, 100));
        root.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 400, 200);

        sw.setChecked(true);

        Field posField = GlassSwitch.class.getDeclaredField("mPosition");
        posField.setAccessible(true);
        androidx.dynamicanimation.animation.FloatValueHolder holder =
                (androidx.dynamicanimation.animation.FloatValueHolder) posField.get(sw);
        assertEquals(1f, holder.getValue(), 0.001f);
    }

    @Test
    public void tiltGlassCardSettlesImmediatelyAtZeroAnimatorScale() {
        Context context = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);

        TiltGlassCard card = new TiltGlassCard(context);
        card.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY));
        card.layout(0, 0, 200, 200);

        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 180f, 100f, 0);
        card.dispatchTouchEvent(down);
        down.recycle();

        assertEquals(1.02f, card.getScaleX(), 0.001f);
        assertTrue(card.getRotationY() > 0f);
    }
}
