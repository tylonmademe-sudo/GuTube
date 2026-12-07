package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository;
import com.newtube.mobile.gmie.GmieObservability;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Real-time layout-adaptive skeleton & instant chip cache for MeeTune.
 * Mirrors the exact pixel geometry of FlexCarouselView, meetune_tile, meetune_song_row,
 * and meetune_card_big, and skips skeletons completely on already-cached mood chips.
 */
public final class AdaptiveSkeletonEngine {

    private static final String PREFS_NAME = "meetune_adaptive_skeleton_v1";
    private static final int MAX_CACHED_PAGES = 12;
    private static final int FILL_PRIMARY = 0x1EFFFFFF;
    private static final int FILL_SECONDARY = 0x14FFFFFF;
    private static final int FILL_SUBTLE = 0x0FFFFFFF;

    public static final class CacheEntry {
        @NonNull public final String accountKey;
        @NonNull public final String surface;
        @NonNull public final String chipKey;
        @NonNull public final String queryContext;
        @NonNull public final List<MeeTuneAdapter.Row> rows;
        public final long tasteGeneration;
        public final long timestampMs;
        public volatile boolean stale;

        CacheEntry(
                @NonNull String accountKey,
                @NonNull String surface,
                @NonNull String chipKey,
                @NonNull String queryContext,
                @NonNull List<MeeTuneAdapter.Row> rows,
                long tasteGeneration,
                long timestampMs) {
            this.accountKey = accountKey;
            this.surface = surface;
            this.chipKey = chipKey;
            this.queryContext = queryContext;
            this.rows = new ArrayList<>(rows);
            this.tasteGeneration = tasteGeneration;
            this.timestampMs = timestampMs;
            this.stale = false;
        }
    }

    private static final Map<String, CacheEntry> sScopedCache =
            new LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > MAX_CACHED_PAGES;
                }
            };

    private AdaptiveSkeletonEngine() {}

    @NonNull
    public static String buildCacheKey(
            @Nullable String accountKey,
            @Nullable String surface,
            @Nullable String chipKey,
            @Nullable String queryContext) {
        String a = accountKey != null ? accountKey.trim() : "";
        String s = surface != null ? surface.trim() : "HOME";
        String c = chipKey != null ? chipKey.trim() : "__ALL__";
        String q = queryContext != null ? queryContext.trim() : "";
        return a + "|" + s + "|" + c + "|" + q;
    }

    @NonNull
    public static String keyForChip(@Nullable MusicApi.Item chip) {
        if (chip == null) return "__ALL__";
        if (!TextUtils.isEmpty(chip.params)) return "p:" + chip.params.trim();
        if (!TextUtils.isEmpty(chip.browseId)) return "b:" + chip.browseId.trim();
        if (!TextUtils.isEmpty(chip.title)) return "t:" + chip.title.trim().toLowerCase(Locale.ROOT);
        return "__ALL__";
    }

    @Nullable
    public static synchronized CacheEntry getCachedEntry(
            @Nullable String accountKey,
            @Nullable String surface,
            @Nullable String chipKey,
            @Nullable String queryContext) {
        return sScopedCache.get(buildCacheKey(accountKey, surface, chipKey, queryContext));
    }

    public static synchronized void putCachedEntry(
            @Nullable String accountKey,
            @Nullable String surface,
            @Nullable String chipKey,
            @Nullable String queryContext,
            @Nullable List<MeeTuneAdapter.Row> rows,
            long tasteGeneration) {
        if (rows == null || rows.isEmpty()) return;
        String key = buildCacheKey(accountKey, surface, chipKey, queryContext);
        sScopedCache.put(key, new CacheEntry(
                accountKey != null ? accountKey : "",
                surface != null ? surface : "HOME",
                chipKey != null ? chipKey : "__ALL__",
                queryContext != null ? queryContext : "",
                rows,
                tasteGeneration,
                System.currentTimeMillis()));
    }

    public static boolean isEntryFresh(
            @Nullable CacheEntry entry,
            long currentTasteGeneration,
            long maxAgeMs) {
        if (entry == null || entry.stale) return false;
        if (entry.tasteGeneration != currentTasteGeneration) return false;
        return (System.currentTimeMillis() - entry.timestampMs) <= maxAgeMs;
    }

    /** Marks all cached entries stale without erasing usable rows (stale-while-revalidate). */
    public static synchronized void markAllStale() {
        int count = 0;
        for (CacheEntry entry : sScopedCache.values()) {
            entry.stale = true;
            count++;
        }
        if (count > 0) {
            GmieDiagnosticsRepository.instance().incrementCacheStaleRefresh();
            GmieObservability.emit(Category.CACHE, "CACHE_STALE", "HOME",
                    null, "entries=" + count, 0L, Outcome.SUCCESS,
                    "Marked cached MeeTune pages stale after taste update", null);
        }
    }

    public static synchronized void clearAccountCache(@Nullable String accountKey) {
        if (accountKey == null) return;
        String prefix = accountKey.trim() + "|";
        sScopedCache.entrySet().removeIf(e -> e.getKey().startsWith(prefix));
    }

    @Nullable
    public static synchronized List<MeeTuneAdapter.Row> getCachedPage(@NonNull String chipKey) {
        CacheEntry entry = getCachedEntry("", "HOME", chipKey, "");
        return entry != null ? entry.rows : null;
    }

    public static synchronized boolean isCacheFresh(@NonNull String chipKey, long maxAgeMs) {
        CacheEntry entry = getCachedEntry("", "HOME", chipKey, "");
        return entry != null && !entry.stale && (System.currentTimeMillis() - entry.timestampMs) <= maxAgeMs;
    }

    public static synchronized void putCachedPage(@NonNull String chipKey,
                                                  @Nullable List<MeeTuneAdapter.Row> rows) {
        putCachedEntry("", "HOME", chipKey, "", rows, 0L);
    }

    public static synchronized void clearPageCache() {
        sScopedCache.clear();
    }

    /**
     * Records the exact ordered row kinds rendered for a chip so future cold loads
     * render a 1:1 matching skeleton layout.
     */
    public static void recordSchema(@NonNull Context ctx, @NonNull String chipKey,
                                    @Nullable List<MeeTuneAdapter.Row> rows) {
        if (rows == null || rows.isEmpty()) return;
        List<String> tokens = new ArrayList<>();
        for (MeeTuneAdapter.Row r : rows) {
            if (r == null || r.type != MeeTuneAdapter.CAROUSEL) continue;
            switch (r.style) {
                case MeeTuneAdapter.BIG:
                    boolean isHero = r.shelf == null || !r.shelf.dial;
                    tokens.add(isHero ? "HERO" : "BIG");
                    break;
                case MeeTuneAdapter.TILE:
                    tokens.add("TILE");
                    break;
                case MeeTuneAdapter.COLUMNS:
                    tokens.add("COLUMNS");
                    break;
                case MeeTuneAdapter.WIDE:
                    tokens.add("WIDE");
                    break;
                default:
                    break;
            }
            if (tokens.size() >= 4) break;
        }
        if (tokens.isEmpty()) return;
        SharedPreferences prefs = ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(chipKey, TextUtils.join(",", tokens)).apply();
    }

    @NonNull
    private static List<String> resolveSchema(@NonNull Context ctx, @NonNull String chipKey,
                                              @Nullable String chipTitle) {
        SharedPreferences prefs = ctx.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String saved = prefs.getString(chipKey, null);
        if (!TextUtils.isEmpty(saved)) {
            String[] parts = saved.split(",");
            List<String> out = new ArrayList<>();
            for (String p : parts) {
                if (!TextUtils.isEmpty(p)) out.add(p.trim());
            }
            if (!out.isEmpty()) return out;
        }
        String label = chipTitle == null ? "" : chipTitle.trim().toLowerCase(Locale.ROOT);
        if (label.contains("podcast")) {
            return Arrays.asList("COLUMNS", "COLUMNS");
        }
        if ("__ALL__".equals(chipKey) || label.isEmpty() || label.equals("all")
                || label.contains("energize") || label.contains("focus") || label.contains("commute")) {
            return Arrays.asList("HERO", "COLUMNS", "TILE");
        }
        // Moods like Workout, Feel good, Relax, Romance, Party lead with Hero + 152dp square tile shelves
        return Arrays.asList("HERO", "TILE", "TILE");
    }

    /**
     * Populates container with adaptive skeleton blocks matching the chip's exact layout schema.
     */
    public static void buildInto(@NonNull ViewGroup container, @NonNull String chipKey,
                                 @Nullable String chipTitle) {
        Context ctx = container.getContext();
        container.removeAllViews();
        int screenWidth = ctx.getResources().getDisplayMetrics().widthPixels;
        List<String> schema = resolveSchema(ctx, chipKey, chipTitle);

        for (int i = 0; i < schema.size(); i++) {
            String token = schema.get(i);
            switch (token) {
                case "HERO":
                    container.addView(buildHeroStage(ctx, screenWidth));
                    break;
                case "TILE":
                    container.addView(buildShelfHeader(ctx, i == 0 ? 14 : 24, 126, false));
                    container.addView(buildTileRow(ctx));
                    break;
                case "COLUMNS":
                    container.addView(buildShelfHeader(ctx, i == 0 ? 14 : 24, 118, true));
                    container.addView(buildSongColumn(ctx));
                    break;
                case "WIDE":
                    container.addView(buildShelfHeader(ctx, i == 0 ? 14 : 24, 112, false));
                    container.addView(buildWideCard(ctx, screenWidth));
                    break;
                case "BIG":
                    container.addView(buildShelfHeader(ctx, i == 0 ? 14 : 24, 134, false));
                    container.addView(buildBigCardRow(ctx));
                    break;
                default:
                    break;
            }
        }
    }

    /**
     * Shared rounded skeleton placeholder drawable for unloaded Glide artwork slots.
     */
    @NonNull
    public static GradientDrawable createArtworkPlaceholder(@NonNull Context ctx, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(0xFF1A1A1E);
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    private static View buildHeroStage(@NonNull Context ctx, int screenWidth) {
        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);

        // Exact FlexCarouselView stage math
        int stageHeight = Math.min(Math.round(screenWidth * 1.12f), dp(ctx, 444));
        int topMargin = -Math.round(stageHeight * 0.13f);
        int bottomMargin = -Math.round(stageHeight * 0.15f);
        int cardSize = Math.round(stageHeight * 0.52f);
        int sideSize = Math.round(cardSize * 0.78f);
        int gap = dp(ctx, 16);
        int centerY = Math.round(stageHeight * 0.455f);
        int cardTop = Math.max(dp(ctx, 8), centerY - (cardSize / 2));
        int sideTop = cardTop + ((cardSize - sideSize) / 2);

        // Section header above Hero Carousel ("In the gym", "Feel-good Bollywood...", etc.)
        wrapper.addView(buildShelfHeader(ctx, 14, 156, false));

        FrameLayout stage = new FrameLayout(ctx);
        stage.setClipChildren(false);
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, stageHeight);
        stageLp.topMargin = topMargin;
        stageLp.bottomMargin = bottomMargin;
        stage.setLayoutParams(stageLp);

        int centerLeft = (screenWidth - cardSize) / 2;

        // Left peeking card
        View leftCard = pill(ctx, FILL_SECONDARY, 20);
        FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams(sideSize, sideSize);
        leftLp.leftMargin = centerLeft - gap - sideSize;
        leftLp.topMargin = sideTop;
        stage.addView(leftCard, leftLp);

        // Center focal card
        View centerCard = pill(ctx, FILL_PRIMARY, 24);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(cardSize, cardSize);
        centerLp.leftMargin = centerLeft;
        centerLp.topMargin = cardTop;
        stage.addView(centerCard, centerLp);

        // Right peeking card
        View rightCard = pill(ctx, FILL_SECONDARY, 20);
        FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(sideSize, sideSize);
        rightLp.leftMargin = centerLeft + cardSize + gap;
        rightLp.topMargin = sideTop;
        stage.addView(rightCard, rightLp);

        // Centered track/mix title below focal card (16dp gap, exact FlexCarouselView alignment)
        View titleBar = pill(ctx, FILL_PRIMARY, 8);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(dp(ctx, 168), dp(ctx, 16));
        titleLp.gravity = Gravity.CENTER_HORIZONTAL;
        titleLp.topMargin = cardTop + cardSize + dp(ctx, 16);
        stage.addView(titleBar, titleLp);

        wrapper.addView(stage);
        return wrapper;
    }

    private static View buildShelfHeader(@NonNull Context ctx, int topDp, int titleWidthDp,
                                         boolean showActionPill) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 20), dp(ctx, topDp), dp(ctx, 20), dp(ctx, 10));

        View title = pill(ctx, FILL_PRIMARY, 9);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(dp(ctx, titleWidthDp), dp(ctx, 19));
        row.addView(title, titleLp);

        View spacer = new View(ctx);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        if (showActionPill) {
            View action = pill(ctx, FILL_SECONDARY, 14);
            row.addView(action, new LinearLayout.LayoutParams(dp(ctx, 68), dp(ctx, 26)));
        }
        return row;
    }

    /**
     * Matches meetune_tile.xml (152x152dp cover, 12dp radius, 14dp gap).
     */
    private static View buildTileRow(@NonNull Context ctx) {
        HorizontalScrollView scroller = new HorizontalScrollView(ctx);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        scroller.setPadding(dp(ctx, 20), 0, dp(ctx, 20), 0);

        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(LinearLayout.HORIZONTAL);

        int tileSize = dp(ctx, 152);
        for (int i = 0; i < 3; i++) {
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    tileSize, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i < 2) cardLp.setMarginEnd(dp(ctx, 14));
            card.setLayoutParams(cardLp);

            View cover = pill(ctx, FILL_PRIMARY, 12);
            card.addView(cover, new LinearLayout.LayoutParams(tileSize, tileSize));

            View t1 = pill(ctx, FILL_PRIMARY, 7);
            LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(dp(ctx, 122), dp(ctx, 14));
            t1Lp.topMargin = dp(ctx, 8);
            card.addView(t1, t1Lp);

            View t2 = pill(ctx, FILL_SUBTLE, 6);
            LinearLayout.LayoutParams t2Lp = new LinearLayout.LayoutParams(dp(ctx, 92), dp(ctx, 12));
            t2Lp.topMargin = dp(ctx, 5);
            card.addView(t2, t2Lp);

            strip.addView(card);
        }
        scroller.addView(strip);
        return scroller;
    }

    /**
     * Matches meetune_song_row.xml (66dp height, 48x48dp cover, 6dp radius, 4 stacked rows).
     */
    private static View buildSongColumn(@NonNull Context ctx) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < 4; i++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(ctx, 20), 0, dp(ctx, 18), 0);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 66)));

            View cover = pill(ctx, FILL_PRIMARY, 6);
            row.addView(cover, new LinearLayout.LayoutParams(dp(ctx, 48), dp(ctx, 48)));

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            textsLp.setMarginStart(dp(ctx, 12));
            textsLp.setMarginEnd(dp(ctx, 12));
            texts.setLayoutParams(textsLp);

            View title = pill(ctx, FILL_PRIMARY, 7);
            texts.addView(title, new LinearLayout.LayoutParams(
                    dp(ctx, i % 2 == 0 ? 176 : 152), dp(ctx, 14)));

            View sub = pill(ctx, FILL_SUBTLE, 6);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    dp(ctx, i % 2 == 0 ? 114 : 132), dp(ctx, 12));
            subLp.topMargin = dp(ctx, 6);
            texts.addView(sub, subLp);

            row.addView(texts);

            View dots = pill(ctx, FILL_SUBTLE, 9);
            row.addView(dots, new LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18)));

            col.addView(row);
        }
        return col;
    }

    /**
     * Matches 16:9 WIDE card (screenWidth - 40dp, 18dp radius).
     */
    private static View buildWideCard(@NonNull Context ctx, int screenWidth) {
        int w = Math.max(dp(ctx, 200), screenWidth - dp(ctx, 40));
        int h = Math.round(w * 9f / 16f);
        View card = pill(ctx, FILL_PRIMARY, 18);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.leftMargin = dp(ctx, 20);
        lp.rightMargin = dp(ctx, 20);
        card.setLayoutParams(lp);
        return card;
    }

    /**
     * Matches meetune_card_big.xml row.
     */
    private static View buildBigCardRow(@NonNull Context ctx) {
        HorizontalScrollView scroller = new HorizontalScrollView(ctx);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        scroller.setPadding(dp(ctx, 20), 0, dp(ctx, 20), 0);

        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 2; i++) {
            View card = pill(ctx, FILL_PRIMARY, 18);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 250), dp(ctx, 250));
            if (i == 0) lp.setMarginEnd(dp(ctx, 14));
            strip.addView(card, lp);
        }
        scroller.addView(strip);
        return scroller;
    }

    private static View pill(@NonNull Context ctx, int color, int radiusDp) {
        View v = new View(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(color);
        bg.setCornerRadius(dp(ctx, radiusDp));
        v.setBackground(bg);
        return v;
    }

    private static int dp(@NonNull Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }
}
