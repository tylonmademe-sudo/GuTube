package com.newtube.mobile.ui.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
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
import java.util.Collections;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class VideoCardAdapterWave3BTest {

    @Test
    public void thumbnailRequestUsesPortrait9x16ForShortsAndLandscape16x9ForNormalVideos() {
        ActivityController<Activity> controller =
                Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();

        Video shortVideo = new Video();
        shortVideo.videoId = "short_1";
        shortVideo.isShorts = true;
        shortVideo.markShorts();

        Video normalVideo = new Video();
        normalVideo.videoId = "normal_1";
        normalVideo.isShorts = false;

        RequestBuilder<?> shortReq = VideoCardAdapter.VideoViewHolder.thumbnailRequest(
                Glide.with(activity), activity, shortVideo);
        RequestBuilder<?> normalReq = VideoCardAdapter.VideoViewHolder.thumbnailRequest(
                Glide.with(activity), activity, normalVideo);

        assertTrue(shortReq.getOverrideWidth() > 0);
        assertTrue(shortReq.getOverrideHeight() > shortReq.getOverrideWidth());
        assertEquals(shortReq.getOverrideWidth() * 16 / 9, shortReq.getOverrideHeight());

        assertTrue(normalReq.getOverrideWidth() > normalReq.getOverrideHeight());
        assertEquals(normalReq.getOverrideWidth() * 9 / 16, normalReq.getOverrideHeight());

        controller.pause().stop().destroy();
    }

    @Test
    public void videoViewHolderUnbindClearsThumbnailAndAvatars() throws Exception {
        ActivityController<Activity> controller =
                Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        activity.setTheme(R.style.Theme_NewTube);

        VideoCardAdapter adapter = new VideoCardAdapter(video -> {}, null);
        FrameLayout parent = new FrameLayout(activity);
        VideoCardAdapter.VideoViewHolder holder =
                (VideoCardAdapter.VideoViewHolder) adapter.onCreateViewHolder(parent, 0);

        ImageView thumb = holder.itemView.findViewById(R.id.video_thumbnail);
        ImageView avatar = holder.itemView.findViewById(R.id.video_avatar);
        ImageView avatar2 = holder.itemView.findViewById(R.id.video_avatar_2);
        assertNotNull(thumb);
        assertNotNull(avatar);

        Glide.with(activity).load(new ColorDrawable(Color.RED)).into(thumb);
        Glide.with(activity).load(new ColorDrawable(Color.BLUE)).into(avatar);
        if (avatar2 != null) {
            Glide.with(activity).load(new ColorDrawable(Color.GREEN)).into(avatar2);
        }

        adapter.onViewRecycled(holder);

        assertNull(thumb.getDrawable());
        assertNull(avatar.getDrawable());
        if (avatar2 != null) {
            assertNull(avatar2.getDrawable());
        }

        controller.pause().stop().destroy();
    }

    @Test
    public void shortsShelfHolderRecycleClearsAttachedTileTargetsWithoutEmptyingAdapter() throws Exception {
        ActivityController<Activity> controller =
                Robolectric.buildActivity(Activity.class).create().start().resume();
        Activity activity = controller.get();
        activity.setTheme(R.style.Theme_NewTube);

        Video shortTile = new Video();
        shortTile.videoId = "tile_1";
        shortTile.title = "Short Tile";
        shortTile.isShorts = true;
        shortTile.markShorts();

        Video shelf = new Video();
        shelf.shortsShelf = Collections.singletonList(shortTile);

        VideoCardAdapter adapter = new VideoCardAdapter(video -> {}, null);
        VideoCardAdapter.ShortsShelfHolder shelfHolder =
                new VideoCardAdapter.ShortsShelfHolder(activity, video -> {}, null);
        activity.setContentView(shelfHolder.itemView);
        shelfHolder.bind(shelf);
        shadowOf(Looper.getMainLooper()).idle();

        Field stripField = VideoCardAdapter.ShortsShelfHolder.class.getDeclaredField("mStrip");
        stripField.setAccessible(true);
        RecyclerView strip = (RecyclerView) stripField.get(shelfHolder);

        Field tilesField = VideoCardAdapter.ShortsShelfHolder.class.getDeclaredField("mTiles");
        tilesField.setAccessible(true);
        VideoCardAdapter tilesAdapter = (VideoCardAdapter) tilesField.get(shelfHolder);

        // Measure and layout the nested horizontal strip so ShortTileHolder attaches and binds.
        strip.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        strip.layout(0, 0, 1080, 600);
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(strip.getChildCount() > 0);
        RecyclerView.ViewHolder childHolder = strip.getChildViewHolder(strip.getChildAt(0));
        assertTrue(childHolder instanceof VideoCardAdapter.VideoViewHolder);

        Field childVideoField = VideoCardAdapter.VideoViewHolder.class.getDeclaredField("mVideo");
        childVideoField.setAccessible(true);
        assertNotNull(childVideoField.get(childHolder));

        adapter.onViewRecycled(shelfHolder);

        assertNull(childVideoField.get(childHolder));
        assertEquals(1, tilesAdapter.getItemCount());

        controller.pause().stop().destroy();
    }
}
