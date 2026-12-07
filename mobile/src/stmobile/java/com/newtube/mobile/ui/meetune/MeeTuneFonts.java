package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import com.liskovsoft.smartyoutubetv2.tv.R;

/**
 * Custom MeeTune typography loader and scoped tree applicator (Display = Roboto SemiCondensed,
 * Sans = Roboto Regular/Medium/SemiBold/Bold). Scoped strictly to MeeTune views so Video Watch
 * and Shorts remain completely untouched.
 */
public final class MeeTuneFonts {
    @Nullable private static volatile Typeface sDisplaySemi;
    @Nullable private static volatile Typeface sDisplayBold;
    @Nullable private static volatile Typeface sSansRegular;
    @Nullable private static volatile Typeface sSansMedium;
    @Nullable private static volatile Typeface sSansSemiBold;
    @Nullable private static volatile Typeface sSansBold;

    private MeeTuneFonts() {
    }

    public static Typeface displaySemiBold(@NonNull Context context) {
        Typeface cached = sDisplaySemi;
        if (cached != null) return cached;
        Typeface loaded = ResourcesCompat.getFont(context.getApplicationContext(), R.font.roboto_sc_semibold);
        Typeface out = loaded != null ? loaded : Typeface.DEFAULT_BOLD;
        sDisplaySemi = out;
        return out;
    }

    public static Typeface displayBold(@NonNull Context context) {
        Typeface cached = sDisplayBold;
        if (cached != null) return cached;
        Typeface loaded = ResourcesCompat.getFont(context.getApplicationContext(), R.font.roboto_sc_bold);
        Typeface out = loaded != null ? loaded : Typeface.DEFAULT_BOLD;
        sDisplayBold = out;
        return out;
    }

    public static Typeface sansRegular(@NonNull Context context) {
        Typeface cached = sSansRegular;
        if (cached != null) return cached;
        Typeface loaded = ResourcesCompat.getFont(context.getApplicationContext(), R.font.roboto_regular);
        Typeface out = loaded != null ? loaded : Typeface.DEFAULT;
        sSansRegular = out;
        return out;
    }

    public static Typeface sansMedium(@NonNull Context context) {
        Typeface cached = sSansMedium;
        if (cached != null) return cached;
        Typeface loaded = ResourcesCompat.getFont(context.getApplicationContext(), R.font.roboto_medium);
        Typeface out = loaded != null ? loaded : Typeface.DEFAULT;
        sSansMedium = out;
        return out;
    }

    public static Typeface sansSemiBold(@NonNull Context context) {
        Typeface cached = sSansSemiBold;
        if (cached != null) return cached;
        Typeface loaded = ResourcesCompat.getFont(context.getApplicationContext(), R.font.roboto_semibold);
        Typeface out = loaded != null ? loaded : Typeface.DEFAULT_BOLD;
        sSansSemiBold = out;
        return out;
    }

    public static Typeface sansBold(@NonNull Context context) {
        Typeface cached = sSansBold;
        if (cached != null) return cached;
        Typeface loaded = ResourcesCompat.getFont(context.getApplicationContext(), R.font.roboto_bold);
        Typeface out = loaded != null ? loaded : Typeface.DEFAULT_BOLD;
        sSansBold = out;
        return out;
    }

    /**
     * Recursively applies @font/meetune_sans across all TextViews in {@code root} (and @font/meetune_display
     * for bold headings / explicit display IDs), without touching external Video Watch / Shorts screens.
     */
    public static void applyTree(@Nullable View root, int... displayIds) {
        if (root == null) return;
        Context ctx = root.getContext();
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            int id = tv.getId();
            if (isIn(id, displayIds)) {
                boolean isBold = isBoldTextView(tv);
                tv.setTypeface(isBold ? displayBold(ctx) : displaySemiBold(ctx));
            } else {
                tv.setTypeface(pickSansFor(ctx, tv));
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyTree(vg.getChildAt(i), displayIds);
            }
        }
    }

    private static Typeface pickSansFor(Context ctx, TextView tv) {
        Typeface cur = tv.getTypeface();
        if (cur != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                int w = cur.getWeight();
                if (w >= 650) return sansBold(ctx);
                if (w >= 550) return sansSemiBold(ctx);
                if (w >= 450) return sansMedium(ctx);
            }
            if (cur.isBold()) return sansBold(ctx);
        }
        return sansRegular(ctx);
    }

    private static boolean isBoldTextView(TextView tv) {
        Typeface cur = tv.getTypeface();
        if (cur == null) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cur.getWeight() >= 650) return true;
        return cur.isBold();
    }

    private static boolean isIn(int id, int[] ids) {
        if (id == View.NO_ID || ids == null) return false;
        for (int candidate : ids) {
            if (id == candidate) return true;
        }
        return false;
    }
}
