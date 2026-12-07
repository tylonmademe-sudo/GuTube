package com.newtube.mobile.ui.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobileChannelPostsInsetTest {

    @Test
    public void miniPlayerVisibilityAndLayoutTransitionsUpdateBottomInsetAndPreserveHorizontalPadding() {
        Application app = RuntimeEnvironment.getApplication();
        Intent intent = new Intent(app, MobileChannelPostsActivity.class);
        ActivityController<MobileChannelPostsActivity> controller =
                Robolectric.buildActivity(MobileChannelPostsActivity.class, intent).create().start().resume();
        MobileChannelPostsActivity activity = controller.get();

        RecyclerView list = activity.findViewById(R.id.mobile_posts_list);
        View miniCard = activity.findViewById(R.id.mobile_mini_player);
        assertNotNull(list);
        assertNotNull(miniCard);
        assertFalse(list.getClipToPadding());

        int basePaddingBottom = list.getPaddingBottom();

        // Simulate mini-player becoming visible with height 120px and bottom margin.
        miniCard.setVisibility(View.VISIBLE);
        miniCard.layout(0, 0, 320, 120);
        miniCard.getViewTreeObserver().dispatchOnGlobalLayout();

        int bottomMargin = miniCard.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                ? ((ViewGroup.MarginLayoutParams) miniCard.getLayoutParams()).bottomMargin
                : 0;
        int gapPx = Math.round(12 * list.getResources().getDisplayMetrics().density);
        int expectedVisibleBottom = basePaddingBottom + 120 + bottomMargin + gapPx;
        assertEquals(expectedVisibleBottom, list.getPaddingBottom());

        // Trigger the activity's tablet horizontal-centering layout listener; bottom inset must stay intact.
        list.layout(0, 0, 1200, 800);
        assertEquals(expectedVisibleBottom, list.getPaddingBottom());
        assertTrue(list.getPaddingLeft() > 0);

        // Hide mini-player -> inset returns to basePaddingBottom.
        miniCard.setVisibility(View.GONE);
        miniCard.getViewTreeObserver().dispatchOnGlobalLayout();
        assertEquals(basePaddingBottom, list.getPaddingBottom());

        // Show mini-player again -> inset re-applied cleanly.
        miniCard.setVisibility(View.VISIBLE);
        miniCard.layout(0, 0, 320, 120);
        miniCard.getViewTreeObserver().dispatchOnGlobalLayout();
        assertEquals(expectedVisibleBottom, list.getPaddingBottom());

        controller.pause().stop().destroy();
    }
}
