package com.newtube.mobile.ui.meetune;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MeeTuneWave2ATest {

    private static MeeTuneAdapter.Host noopHost() {
        return new MeeTuneAdapter.Host() {
            @Override public void open(MusicApi.Item item, List<MusicApi.Item> siblings) { }
            @Override public void showAll(MusicApi.Shelf shelf) { }
            @Override public void playAll(List<MusicApi.Item> songs) { }
            @Override public void songMenu(View anchor, MusicApi.Item item) { }
            @Override public void save(MusicApi.Item head, ImageView icon) { }
            @Override public void pageMenu(View anchor, MusicApi.Item head) { }
            @Override public void find(String query) { }
            @Override public void addToPlaylist(MusicApi.Item item) { }
            @Override public void cardMenu(View anchor, MusicApi.Item card) { }
        };
    }

    @SuppressWarnings("unchecked")
    private static RecyclerView.Adapter<RecyclerView.ViewHolder> createShelfChildAdapter(
            Context themed, int style, List<MusicApi.Item> items) {
        RecyclerView parent = new RecyclerView(themed);
        parent.setLayoutManager(new LinearLayoutManager(themed));
        MeeTuneAdapter outer = new MeeTuneAdapter(noopHost());
        MeeTuneAdapter.Row row = new MeeTuneAdapter.Row(MeeTuneAdapter.CAROUSEL);
        row.style = style;
        row.shelf = new MusicApi.Shelf();
        row.shelf.items.addAll(items);
        outer.setRows(Collections.singletonList(row));

        RecyclerView.ViewHolder outerHolder = outer.onCreateViewHolder(parent, MeeTuneAdapter.CAROUSEL);
        outer.onBindViewHolder(outerHolder, 0);
        RecyclerView shelfList = (RecyclerView) outerHolder.itemView;
        return (RecyclerView.Adapter<RecyclerView.ViewHolder>) shelfList.getAdapter();
    }

    private static View findClickableWithText(View view, String targetText) {
        if (view instanceof android.widget.TextView
                && targetText.equals(((android.widget.TextView) view).getText().toString())) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findClickableWithText(group.getChildAt(i), targetText);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Test
    public void gridRoundArtistGetsPositiveSquareRadiusAndNonRoundPreservesRadius() {
        MeeTuneActivity activity = Robolectric.buildActivity(MeeTuneActivity.class).create().get();
        try {
            RecyclerView parent = new RecyclerView(activity);
            parent.setLayoutManager(new LinearLayoutManager(activity));

            MusicApi.Item artist = new MusicApi.Item();
            artist.title = "Artist";
            artist.round = true;
            MusicApi.Item album = new MusicApi.Item();
            album.title = "Album";
            album.round = false;

            RecyclerView.Adapter<RecyclerView.ViewHolder> childAdapter =
                    createShelfChildAdapter(activity, MeeTuneAdapter.GRID, Arrays.asList(artist, album));
            RecyclerView.ViewHolder holder = childAdapter.onCreateViewHolder(parent, MeeTuneAdapter.GRID);
            MaterialCardView card = holder.itemView.findViewById(R.id.meetune_art_card);

            assertTrue("GRID card width must be positive", card.getLayoutParams().width > 0);
            assertEquals("GRID card must be square", card.getLayoutParams().height, card.getLayoutParams().width);
            float expectedConfiguredRadius = card.getRadius();

            childAdapter.onBindViewHolder(holder, 0);
            assertEquals(card.getLayoutParams().width / 2f, card.getRadius(), 0.01f);
            assertTrue(card.getRadius() > 0f);

            childAdapter.onBindViewHolder(holder, 1);
            assertEquals(expectedConfiguredRadius, card.getRadius(), 0.01f);
        } finally {
            activity.finish();
        }
    }

    @Test
    public void tilesCarouselLayoutPreserved() {
        MeeTuneActivity activity = Robolectric.buildActivity(MeeTuneActivity.class).create().get();
        try {
            RecyclerView parent = new RecyclerView(activity);
            parent.setLayoutManager(new LinearLayoutManager(activity));

            MusicApi.Item artist = new MusicApi.Item();
            artist.title = "Tile Artist";
            artist.round = true;
            MusicApi.Item album = new MusicApi.Item();
            album.title = "Tile Album";
            album.round = false;

            RecyclerView.Adapter<RecyclerView.ViewHolder> childAdapter =
                    createShelfChildAdapter(activity, MeeTuneAdapter.TILE, Arrays.asList(artist, album));
            RecyclerView.ViewHolder holder = childAdapter.onCreateViewHolder(parent, MeeTuneAdapter.TILE);
            MaterialCardView card = holder.itemView.findViewById(R.id.meetune_art_card);
            float expectedConfiguredRadius = card.getRadius();

            childAdapter.onBindViewHolder(holder, 0);
            assertEquals(card.getLayoutParams().width / 2f, card.getRadius(), 0.01f);

            childAdapter.onBindViewHolder(holder, 1);
            assertEquals(expectedConfiguredRadius, card.getRadius(), 0.01f);
        } finally {
            activity.finish();
        }
    }

    @Test
    public void scrolledPageMenuSaveUpdatesStateAndLibraryWhenHeaderOffScreen() throws Exception {
        MeeTuneActivity activity = Robolectric.buildActivity(MeeTuneActivity.class).create().start().resume().get();
        try {
            Field listField = MeeTuneActivity.class.getDeclaredField("mList");
            listField.setAccessible(true);
            RecyclerView list = (RecyclerView) listField.get(activity);
            list.setLayoutManager(new LinearLayoutManager(activity) {
                @Override
                public View findViewByPosition(int position) {
                    return null;
                }
            });

            String browseId = "VLPL_SCROLL_SAVE_TEST";
            MeeTuneLibrary.setSaved(activity, browseId, new MusicApi.Item(), false);
            assertFalse(MeeTuneLibrary.isSaved(activity, browseId));

            Field stackField = MeeTuneActivity.class.getDeclaredField("mStack");
            stackField.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Collection<MeeTuneActivity.Page> stack =
                    (java.util.Collection<MeeTuneActivity.Page>) stackField.get(activity);
            MeeTuneActivity.Page page = new MeeTuneActivity.Page(0);
            page.browseId = browseId;
            stack.add(page);

            MusicApi.Item head = new MusicApi.Item();
            head.title = "Test Playlist";
            head.saveId = "PL_SCROLL_SAVE_TEST";
            head.saved = false;

            View anchor = new View(activity);
            activity.pageMenu(anchor, head);

            PopupWindow popup = Shadows.shadowOf(activity.getApplication()).getLatestPopupWindow();
            assertTrue("pageMenu should open a PopupWindow", popup != null && popup.getContentView() != null);
            View saveRow = findClickableWithText(popup.getContentView(), activity.getString(R.string.meetune_save));
            assertTrue("Save menu row should exist", saveRow != null);
            View target = saveRow;
            while (target != null && !target.isClickable() && target.getParent() instanceof View) {
                target = (View) target.getParent();
            }
            target.performClick();

            assertTrue("head.saved should toggle to true even when position 0 is off-screen", head.saved);
            assertTrue("MeeTuneLibrary should persist saved state", MeeTuneLibrary.isSaved(activity, browseId));

            MeeTuneLibrary.setSaved(activity, browseId, head, false);
        } finally {
            activity.finish();
        }
    }

    @Test
    public void renderStartsFrostInWithoutImmediateAlphaOverwriteAndMessageRestoresAlpha() throws Exception {
        MeeTuneActivity activity = Robolectric.buildActivity(MeeTuneActivity.class).create().start().resume().get();
        try {
            Field listField = MeeTuneActivity.class.getDeclaredField("mList");
            listField.setAccessible(true);
            RecyclerView list = (RecyclerView) listField.get(activity);

            MeeTuneActivity.Page page = new MeeTuneActivity.Page(1);
            page.rows = new ArrayList<>();
            MeeTuneAdapter.Row titleRow = new MeeTuneAdapter.Row(MeeTuneAdapter.TITLE);
            titleRow.shelf = new MusicApi.Shelf();
            titleRow.shelf.title = "Explore";
            page.rows.add(titleRow);

            Method renderMethod = MeeTuneActivity.class.getDeclaredMethod("render", MeeTuneActivity.Page.class);
            renderMethod.setAccessible(true);
            renderMethod.invoke(activity, page);

            assertEquals(View.VISIBLE, list.getVisibility());
            assertTrue("render() must not overwrite frostIn initial alpha(0f) with 1f", list.getAlpha() < 1f);

            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
            assertEquals(1f, list.getAlpha(), 0.01f);

            list.setAlpha(0f);
            Method messageMethod = MeeTuneActivity.class.getDeclaredMethod(
                    "message", String.class, String.class, Runnable.class);
            messageMethod.setAccessible(true);
            messageMethod.invoke(activity, "Offline", null, null);
            assertEquals(View.VISIBLE, list.getVisibility());
            assertEquals(1f, list.getAlpha(), 0.01f);
        } finally {
            activity.finish();
        }
    }
}
