package com.newtube.mobile.ui.meetune;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.common.Glass;
import com.newtube.mobile.ui.common.GlassNavBar;
import com.newtube.mobile.ui.common.GlassView;
import com.newtube.mobile.ui.common.NavLens;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MeeTuneWave2DTest {

    private static final int TAB_HOME = 1001;
    private static final int TAB_EXPLORE = 1002;
    private static final int TAB_LIBRARY = 1003;

    private static final class Fixture {
        final Activity activity;
        final GlassView bar;
        final BottomNavigationView nav;
        final NavLens lens;
        final List<Integer> chosen = new ArrayList<>();
        final List<Integer> reselected = new ArrayList<>();
        final List<Integer> lensVisibilityAtCallback = new ArrayList<>();

        Fixture(boolean withLens) {
            activity = Robolectric.buildActivity(Activity.class).setup().get();
            activity.setTheme(R.style.Theme_NewTube);
            NavLens.setEnabled(activity, true);

            FrameLayout root = new FrameLayout(activity);
            bar = new GlassView(activity, null);
            nav = new BottomNavigationView(activity);
            Menu menu = nav.getMenu();
            menu.add(Menu.NONE, TAB_HOME, 0, "Home");
            menu.add(Menu.NONE, TAB_EXPLORE, 1, "Explore");
            menu.add(Menu.NONE, TAB_LIBRARY, 2, "Library");
            bar.addView(nav, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(bar, new FrameLayout.LayoutParams(1080, 160));

            if (withLens) {
                lens = new NavLens(activity, null);
                lens.setVisibility(View.GONE);
                root.addView(lens, new FrameLayout.LayoutParams(240, 140));
            } else {
                lens = null;
            }
            ((ViewGroup) activity.findViewById(android.R.id.content)).addView(
                    root, new FrameLayout.LayoutParams(1080, 300));

            new GlassNavBar(activity, bar, nav, lens, new GlassNavBar.Listener() {
                @Override
                public void onChosen(int itemId) {
                    chosen.add(itemId);
                    if (lens != null) {
                        lensVisibilityAtCallback.add(lens.getVisibility());
                    }
                }

                @Override
                public void onReselected(int itemId) {
                    reselected.add(itemId);
                }
            });

            root.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 1080, 300);
        }

        void finish() {
            NavLens.setEnabled(activity, true);
            activity.finish();
        }
    }

    @Test
    public void tabSelectionInvokesOnChosenSynchronouslyAfterLensStarts() {
        Fixture f = new Fixture(true);
        try {
            boolean lensActive = NavLens.supported(f.activity) && Glass.isLiquid(f.activity);
            f.nav.setSelectedItemId(TAB_EXPLORE);

            // Synchronously invoked without waiting for next VSync / idleMainLooper()
            assertEquals(Collections.singletonList(TAB_EXPLORE), f.chosen);
            if (lensActive) {
                assertEquals(Collections.singletonList(View.VISIBLE), f.lensVisibilityAtCallback);
            }
        } finally {
            f.finish();
        }
    }

    @Test
    public void rapidConsecutiveTabSelectionsInvokeInOrderWithNoDeferredCallbacks() {
        Fixture f = new Fixture(true);
        try {
            f.nav.setSelectedItemId(TAB_EXPLORE);
            f.nav.setSelectedItemId(TAB_LIBRARY);

            assertEquals(Arrays.asList(TAB_EXPLORE, TAB_LIBRARY), f.chosen);

            // Advancing looper must not fire any extra/stale deferred onChosen callbacks
            ShadowLooper.idleMainLooper();
            assertEquals(Arrays.asList(TAB_EXPLORE, TAB_LIBRARY), f.chosen);
        } finally {
            f.finish();
        }
    }

    @Test
    public void reselectBehaviorPreservedSynchronously() {
        Fixture f = new Fixture(true);
        try {
            f.nav.setSelectedItemId(TAB_HOME);
            assertTrue(f.reselected.contains(TAB_HOME));
        } finally {
            f.finish();
        }
    }

    @Test
    public void navigationWorksWhenNavLensDisabledOrUnsupported() {
        Fixture f = new Fixture(false);
        try {
            NavLens.setEnabled(f.activity, false);
            f.nav.setSelectedItemId(TAB_EXPLORE);
            assertEquals(Collections.singletonList(TAB_EXPLORE), f.chosen);

            NavLens.setEnabled(f.activity, true);
            f.nav.setSelectedItemId(TAB_LIBRARY);
            assertEquals(Arrays.asList(TAB_EXPLORE, TAB_LIBRARY), f.chosen);
        } finally {
            f.finish();
        }
    }
}
