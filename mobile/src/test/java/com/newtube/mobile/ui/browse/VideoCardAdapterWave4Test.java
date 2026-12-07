package com.newtube.mobile.ui.browse;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class VideoCardAdapterWave4Test {

    @Test
    public void videoViewHolderCachesStackViewsAndReusesLiveBadgeDrawable() throws Exception {
        ActivityController<Activity> controller =
                Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        activity.setTheme(R.style.Theme_NewTube);

        VideoCardAdapter adapter = new VideoCardAdapter(video -> {}, null);
        FrameLayout parent = new FrameLayout(activity);
        VideoCardAdapter.VideoViewHolder holder =
                (VideoCardAdapter.VideoViewHolder) adapter.onCreateViewHolder(parent, 0);

        Field stackBackField = VideoCardAdapter.VideoViewHolder.class.getDeclaredField("mStackBack");
        stackBackField.setAccessible(true);
        Field stackMidField = VideoCardAdapter.VideoViewHolder.class.getDeclaredField("mStackMid");
        stackMidField.setAccessible(true);
        assertSame(holder.itemView.findViewById(R.id.video_stack_back), stackBackField.get(holder));
        assertSame(holder.itemView.findViewById(R.id.video_stack_mid), stackMidField.get(holder));

        Video liveVideo = new Video();
        liveVideo.videoId = "live_1";
        liveVideo.title = "Live Stream";
        liveVideo.isLive = true;

        holder.bind(liveVideo, null);
        TextView badge = holder.badge();
        Drawable firstLiveBg = badge.getBackground();
        assertNotNull(firstLiveBg);
        assertTrue(badge.getVisibility() == View.VISIBLE);

        // Binding another live video must reuse the cached live badge Drawable.
        Video liveVideo2 = new Video();
        liveVideo2.videoId = "live_2";
        liveVideo2.title = "Live Stream 2";
        liveVideo2.isLive = true;
        holder.bind(liveVideo2, null);
        assertSame(firstLiveBg, badge.getBackground());

        // Binding a normal video with a badge must restore mBadgeGlass.
        Video normalVideo = new Video();
        normalVideo.videoId = "norm_1";
        normalVideo.title = "Normal";
        normalVideo.badge = "10:00";
        holder.bind(normalVideo, null);
        Drawable glassBg = badge.getBackground();
        assertNotNull(glassBg);
        assertTrue(glassBg != firstLiveBg);

        controller.pause().stop().destroy();
    }
}
