package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.common.AppFont;
import com.newtube.mobile.ui.common.Haptics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Native Android GPU port of React Bits <FlexCarousel/> ("liquid" preset with bloom intro,
 * 240Hz infinite-wrap spring physics, velocity squeeze, focus zoom, title-only caption,
 * and API 33+ AGSL lens & 12-tap spectral dispersion post-process).
 */
final class FlexCarouselView extends FrameLayout {
    interface OnSelectListener {
        void onSelect(MusicApi.Item item, List<MusicApi.Item> siblings);
    }

    public interface AmbientListener {
        void onAmbientUpdate(@Nullable Bitmap currentReflection,
                             @Nullable Bitmap neighborReflection,
                             float blend,
                             float shiftPx,
                             boolean animateTransition);
    }

    // Hero stage proportions shared with MeeTuneAdapter / MeeTuneActivity (~17% bigger hero scale)
    static final float STAGE_WIDTH_RATIO = 1.12f;
    static final int STAGE_MAX_HEIGHT_DP = 444;

    // Locked preset ("liquid") + hero sizing & touch tuning
    private static final float LENS_WIDTH = 1.0f;
    private static final float LENS_HEIGHT = 1.18f;
    private static final float TILT_DEG = 62f;
    private static final float EXPONENT = 2.0f; // roundness = 1.0f
    private static final float BEND = 0.28f;
    private static final float REACH = 0.38f;
    private static final float CURL = 0f; // "twist"
    private static final float DISPERSION = 0.45f;
    private static final float INTRO_DURATION_S = 1.6f;
    static final float CARD_HEIGHT_FRAC = 0.52f;
    static final float HOME_Y_FRAC = 0.455f;
    private static final float GAP_DP = 16.5f;
    private static final int REFLECTION_SIZE_PX = 64;
    private static final int REFLECTION_BLUR_RADIUS = 3;
    private static final int REFLECTION_BLUR_PASSES = 3;
    private static final float SQUEEZE = 0.16f;
    private static final float READY_FADE_S = 0.45f;
    private static final float IMAGE_ZOOM = 1.08f;

    private static final float SPRING_STIFFNESS = 78f;
    private static final float SPRING_DAMPING = 2f * (float) Math.sqrt(SPRING_STIFFNESS);
    private static final float FOCUS_STIFFNESS = 64f;
    private static final float FOCUS_DAMPING = (float) (2.0 * Math.sqrt(FOCUS_STIFFNESS));
    private static final float SUB_STEP = 1f / 240f;

    private static final PathInterpolator CAPTION_INTERP = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    private static final String LENS_AGSL =
            "uniform shader tScene;\n"
            + "uniform float2 uResolution;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float2 uHalf;\n"
            + "uniform float uAngle;\n"
            + "uniform float uExponent;\n"
            + "uniform float uInner;\n"
            + "uniform float uOuter;\n"
            + "uniform float uFlow;\n"
            + "uniform float uCurl;\n"
            + "uniform float uDispersion;\n"
            + "uniform float uStrength;\n"
            + "uniform float uSceneAlpha;\n"
            + "\n"
            + "half4 sampleScene(float2 p) {\n"
            + "    if (p.x < 0.0 || p.y < 0.0 || p.x > uResolution.x || p.y > uResolution.y) {\n"
            + "        return half4(0.0);\n"
            + "    }\n"
            + "    return tScene.eval(p);\n"
            + "}\n"
            + "\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    float2 fragGL = float2(fragCoord.x, uResolution.y - fragCoord.y);\n"
            + "    float2 centerGL = float2(uCenter.x, uResolution.y - uCenter.y);\n"
            + "    float2 rel = fragGL - centerGL;\n"
            + "\n"
            + "    float ca = cos(uAngle);\n"
            + "    float sa = sin(uAngle);\n"
            + "    float2 local = float2(ca * rel.x + sa * rel.y, -sa * rel.x + ca * rel.y);\n"
            + "    float2 k = max(abs(local) / max(uHalf, float2(1.0)), float2(1e-5));\n"
            + "    float nd = pow(pow(k.x, uExponent) + pow(k.y, uExponent), 1.0 / uExponent);\n"
            + "    float2 grad = pow(k, float2(uExponent - 1.0)) * sign(local) / max(uHalf, float2(1.0)) * pow(nd, 1.0 - uExponent);\n"
            + "    float glen = max(length(grad), 1e-6);\n"
            + "    float edge = (nd - 1.0) / glen;\n"
            + "    float2 outward = grad / glen;\n"
            + "    float2 normal = float2(ca * outward.x - sa * outward.y, sa * outward.x + ca * outward.y);\n"
            + "    float2 along = float2(-normal.y, normal.x);\n"
            + "\n"
            + "    float t = clamp((edge + uInner) / max(uInner + uOuter, 1.0), 0.0, 1.0);\n"
            + "    float ramp = t * t * t * (t * (t * 6.0 - 15.0) + 10.0);\n"
            + "    float slope = 16.0 * t * t * (1.0 - t) * (1.0 - t);\n"
            + "    float reachX = rel.x / max(uResolution.x * 0.5, 1.0);\n"
            + "    float side = smoothstep(0.02, 0.3, abs(reachX)) * (uCurl == 0.0 ? sign(reachX) : uCurl);\n"
            + "    float lift = ramp * side * uFlow * uStrength;\n"
            + "    float2 swirl = along * along.y * side * slope * uFlow * uStrength * 0.35;\n"
            + "    float2 driftGL = float2(0.0, -lift) - swirl;\n"
            + "    float2 shiftedPx = float2(fragCoord.x + driftGL.x, fragCoord.y - driftGL.y);\n"
            + "\n"
            + "    half4 color = sampleScene(shiftedPx);\n"
            + "    float2 spreadPx = float2(0.0, -(side * slope * uFlow * uStrength) * uDispersion);\n"
            + "    float spreadLen = length(spreadPx);\n"
            + "\n"
            + "    if (color.a > 0.002 && spreadLen > 0.25) {\n"
            + "        float3 base = float3(color.rgb) / float(color.a);\n"
            + "        float3 sumColor = float3(0.0);\n"
            + "        float3 sumWeight = float3(0.0);\n"
            + "        for (int i = 0; i < 12; i++) {\n"
            + "            float s = (float(i) + 0.5) / 12.0;\n"
            + "            half4 c = sampleScene(shiftedPx + spreadPx * (s - 0.5));\n"
            + "            float3 w = max(1.0 - abs(float3(s) - float3(0.15, 0.5, 0.85)) * 2.6, 0.0) * float(c.a);\n"
            + "            sumColor += float3(c.rgb) * (w / max(float(c.a), 0.002));\n"
            + "            sumWeight += w;\n"
            + "        }\n"
            + "        float3 split = mix(base, sumColor / max(sumWeight, float3(1e-4)), clamp(sumWeight * 2.0, 0.0, 1.0));\n"
            + "        color.rgb = half3(mix(float3(color.rgb), clamp(split, 0.0, 1.0) * float(color.a), smoothstep(0.25, 1.5, spreadLen)));\n"
            + "    }\n"
            + "\n"
            + "    return color * uSceneAlpha;\n"
            + "}\n";

    private static final class Slot {
        final MusicApi.Item item;
        @Nullable Bitmap bitmap;
        @Nullable Bitmap reflectionBitmap;
        float aspect = 1.0f;
        float ready;
        boolean loaded;
        int placeholderColor = 0xFF222226;
        float w;
        float center;
        float rel;
        float drawX;
        float drawY;
        float drawW;
        float drawH;
        float drawAlpha;
        @Nullable CustomTarget<Drawable> target;

        Slot(MusicApi.Item item) {
            this.item = item;
        }
    }

    private final StageView mStage;
    private final AppCompatTextView mTitleView;
    private final float mDensity;

    private final List<MusicApi.Item> mBoundItems = new ArrayList<>();
    @Nullable private String mBoundKey;
    @Nullable private OnSelectListener mOnSelect;
    @Nullable private AmbientListener mAmbientListener;
    private int mCaptionIndex = -1;
    private float mTitleRestingY = Float.NaN;

    FlexCarouselView(Context context) {
        super(context);
        mDensity = context.getResources().getDisplayMetrics().density;
        setClipChildren(false);
        setClipToPadding(false);

        mStage = new StageView(context);
        addView(mStage, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Clean centered playlist title only (MeeTune Display font, 16dp below centered card bottom)
        int onSurface = ContextCompat.getColor(context, R.color.mobile_color_on_surface);
        mTitleView = new AppCompatTextView(context);
        mTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        mTitleView.setTypeface(MeeTuneFonts.displaySemiBold(context));
        mTitleView.setTextColor(onSurface);
        mTitleView.setGravity(Gravity.CENTER);
        mTitleView.setIncludeFontPadding(false);
        mTitleView.setMaxLines(1);
        mTitleView.setHorizontallyScrolling(false);
        mTitleView.setEllipsize(TextUtils.TruncateAt.END);
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                mTitleView, 11, 16, 1, TypedValue.COMPLEX_UNIT_SP);

        int titleH = Math.round(28 * mDensity);
        addView(mTitleView, new LayoutParams(LayoutParams.MATCH_PARENT, titleH, Gravity.CENTER_HORIZONTAL));
    }

    private int computeTitleWidthPx(int stageW, float cardH) {
        int sideMargin = Math.round(28 * mDensity);
        int maxAvail = Math.max(Math.round(120 * mDensity), stageW - 2 * sideMargin);
        int cardBound = Math.max(Math.round(220 * mDensity), Math.round(cardH * 1.24f));
        return Math.min(maxAvail, cardBound);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int stageW = MeasureSpec.getSize(widthMeasureSpec);
        int stageH = MeasureSpec.getSize(heightMeasureSpec);
        if (stageW > 0 && stageH > 0) {
            int targetW = computeTitleWidthPx(stageW, stageH * CARD_HEIGHT_FRAC);
            LayoutParams lp = (LayoutParams) mTitleView.getLayoutParams();
            if (lp.width != targetW || lp.gravity != Gravity.CENTER_HORIZONTAL) {
                lp.width = targetW;
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                mTitleView.setLayoutParams(lp);
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    void bind(List<MusicApi.Item> items, OnSelectListener onSelect) {
        mOnSelect = onSelect;
        String key = buildItemsKey(items);
        if (key.equals(mBoundKey)) {
            mStage.ensureAllArtLoaded();
            mCaptionIndex = -1;
            updateCaptions(mStage.currentIndex(), false);
            return; // Avoid re-triggering bloom intro on RecyclerView rebind
        }
        mBoundKey = key;
        mBoundItems.clear();
        mBoundItems.addAll(items);
        mCaptionIndex = -1;
        mStage.setItems(items);
    }

    void ensureArtLoaded() {
        mStage.ensureAllArtLoaded();
    }

    public void setAmbientListener(@Nullable AmbientListener listener) {
        mAmbientListener = listener;
        if (listener != null) {
            mStage.forceEmitAmbient(false);
        }
    }

    float getCardCenterOffsetY() {
        return getHeight() * HOME_Y_FRAC;
    }

    float getCardHeightPx() {
        return getHeight() * CARD_HEIGHT_FRAC;
    }

    float getCaptionBottomOffsetY() {
        int h = getHeight();
        if (h <= 0) return 0f;
        float fallback = h * HOME_Y_FRAC + (h * CARD_HEIGHT_FRAC) * 0.5f + 38f * mDensity;
        if (mTitleView.getVisibility() != VISIBLE) return fallback;
        int capH = mTitleView.getHeight() > 0 ? mTitleView.getHeight() : Math.round(22f * mDensity);
        return Math.max(fallback, mTitleView.getTranslationY() + capH);
    }

    private static String buildItemsKey(List<MusicApi.Item> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            MusicApi.Item it = items.get(i);
            sb.append(i).append(':');
            if (it.videoId != null) sb.append(it.videoId);
            else if (it.browseId != null) sb.append(it.browseId);
            else if (it.title != null) sb.append(it.title);
            sb.append('|');
        }
        return sb.toString();
    }

    private void positionCaptions(int stageW, int stageH, float cardH, float focusLift) {
        if (stageW <= 0 || stageH <= 0) return;
        float top = stageH * HOME_Y_FRAC + (cardH * focusLift) * 0.5f + 16f * mDensity;
        if (Float.isNaN(mTitleRestingY) || Math.abs(mTitleRestingY - top) > 0.5f) {
            mTitleRestingY = top;
            mTitleView.setTranslationY(top);
        }
    }

    private void updateCaptions(int index, boolean animate) {
        if (mBoundItems.isEmpty()) {
            mTitleView.setVisibility(GONE);
            return;
        }
        mTitleView.setVisibility(VISIBLE);
        int count = mBoundItems.size();
        int safe = ((index % count) + count) % count;

        if (safe == mCaptionIndex) return;
        boolean initial = mCaptionIndex < 0;
        mCaptionIndex = safe;

        MusicApi.Item item = mBoundItems.get(safe);
        mTitleView.setText(item.title);
        mTitleView.animate().cancel();
        float baseY = !Float.isNaN(mTitleRestingY) ? mTitleRestingY : mTitleView.getTranslationY();
        if (animate && !initial) {
            mTitleView.setAlpha(0f);
            mTitleView.setTranslationY(baseY + 6f * mDensity);
            mTitleView.animate().translationY(baseY).alpha(1f)
                    .setDuration(420).setInterpolator(CAPTION_INTERP).start();
        } else {
            mTitleView.setTranslationY(baseY);
            mTitleView.setAlpha(1f);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        mTitleView.animate().cancel();
        super.onDetachedFromWindow();
    }

    // ------------------------------------------------------------------------- Stage + AGSL Lens

    private final class StageView extends View {
        private static final int MODE_IDLE = 0;
        private static final int MODE_DRAG = 1;
        private static final int MODE_SPRING = 2;

        private final List<Slot> mSlots = new ArrayList<>();
        private final List<Slot> mSorted = new ArrayList<>();
        private final Paint mCardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Matrix mImageMatrix = new Matrix();
        private final RectF mClipRect = new RectF();
        private final float mTouchSlopPx;
        private final Context mAppContext;

        @Nullable private RuntimeShader mLensShader;
        private boolean mShaderFailed;
        private boolean mEffectApplied;

        // 240Hz spring & interaction state
        private float mPos;
        private float mVel;
        private float mGoal;
        private float mLoop;
        private int mMode = MODE_IDLE;
        private float mEnergy;

        // Focus state
        private int mFocusIdx = -1;
        private int mFocusPendingIdx = -1;
        private long mBindGeneration;
        private boolean mFocusOpen;
        private float mFocusT;
        private float mFocusV;
        private float mFocusTarget;

        // Bloom intro state
        private float mIntroT;
        private boolean mIntroRunning;
        private boolean mIntroDone;

        // Frame loop & sub-stepping
        private boolean mLoopScheduled;
        private long mLastFrameNs;
        private float mAccumulator;
        private int mLastActiveTickIdx = -1;

        // Touch tracking
        private float mDownX;
        private float mDownY;
        private float mAnchorX;
        private float mAnchorPos;
        private boolean mDragging;
        private boolean mAxisLocked;
        @Nullable private VelocityTracker mVelocity;

        // Ambient hook deduplication
        private boolean mHasAmbEmission;
        private int mLastAmbCurIdx = -1;
        private int mLastAmbNbrIdx = -1;
        @Nullable private Bitmap mLastAmbCurBmp;
        @Nullable private Bitmap mLastAmbNbrBmp;
        private float mLastAmbBlend = -1f;
        private float mLastAmbShiftPx = Float.NaN;

        StageView(Context context) {
            super(context);
            mAppContext = context.getApplicationContext();
            mTouchSlopPx = ViewConfiguration.get(context).getScaledTouchSlop();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                try {
                    mLensShader = new RuntimeShader(LENS_AGSL);
                } catch (RuntimeException e) {
                    mShaderFailed = true;
                }
            }
        }

        void setItems(List<MusicApi.Item> items) {
            mBindGeneration++;
            clearGlideTargets();
            mSlots.clear();
            mSorted.clear();
            for (MusicApi.Item item : items) {
                Slot slot = new Slot(item);
                mSlots.add(slot);
                loadSlotArt(slot);
            }
            mPos = 0f;
            mVel = 0f;
            mGoal = 0f;
            mMode = MODE_IDLE;
            mEnergy = 0f;
            mFocusIdx = -1;
            mFocusPendingIdx = -1;
            mFocusOpen = false;
            mFocusT = 0f;
            mFocusV = 0f;
            mFocusTarget = 0f;
            mIntroT = 0f;
            mIntroRunning = !mSlots.isEmpty();
            mIntroDone = mSlots.isEmpty();
            mLastActiveTickIdx = 0;
            recomputeStrip();
            if (!mSlots.isEmpty()) {
                mPos = mSlots.get(0).center;
                mGoal = mPos;
            }
            updateCaptions(0, false);
            mEffectApplied = false;
            mHasAmbEmission = false;
            emitAmbient(true, true);
            startLoop();
        }

        private void clearGlideTargets() {
            for (Slot s : mSlots) {
                if (s.target != null) {
                    try {
                        Glide.with(mAppContext).clear(s.target);
                    } catch (Exception ignored) {
                    }
                    s.target = null;
                }
                s.bitmap = null;
                s.reflectionBitmap = null;
                s.loaded = false;
                s.ready = 0f;
            }
        }

        int currentIndex() {
            return mSlots.isEmpty() ? 0 : (mLoop > 0f ? nearest(mPos) : 0);
        }

        void ensureAllArtLoaded() {
            if (mSlots.isEmpty()) return;
            boolean started = false;
            for (int i = 0; i < mSlots.size(); i++) {
                Slot s = mSlots.get(i);
                if (s.bitmap == null && s.target == null) {
                    s.loaded = false;
                    s.ready = 0f;
                    loadSlotArt(s);
                    started = true;
                }
            }
            if (started) {
                startLoop();
                invalidate();
            }
            forceEmitAmbient(false);
        }

        private void loadSlotArt(Slot slot) {
            String url = slot.item.art;
            final long gen = mBindGeneration;
            final MusicApi.Item item = slot.item;
            if (url == null || url.isEmpty()) {
                Drawable fallback = new MeeTuneCover(slot.item.title);
                Bitmap owned = toOwnedBitmap(fallback, 256);
                if (owned != null) applySlotBitmap(slot, owned, gen, item);
                return;
            }
            CustomTarget<Drawable> target = new CustomTarget<Drawable>() {
                @Override
                public void onResourceReady(@NonNull Drawable resource,
                                            @Nullable Transition<? super Drawable> transition) {
                    if (resource instanceof android.graphics.drawable.BitmapDrawable) {
                        Bitmap src = ((android.graphics.drawable.BitmapDrawable) resource).getBitmap();
                        if (src != null && !src.isRecycled()) {
                            if (Math.max(src.getWidth(), src.getHeight()) <= 512) {
                                applySlotBitmap(slot, src, gen, item);
                                return;
                            }
                            REFLECTION_EXEC.execute(() -> {
                                if (src.isRecycled()) return;
                                Bitmap scaled = scaleDownBitmap(src, 512);
                                if (scaled == null) return;
                                post(() -> {
                                    if (mBindGeneration == gen && mSlots.contains(slot) && slot.item == item) {
                                        applySlotBitmap(slot, scaled, gen, item);
                                    } else if (scaled != src && !scaled.isRecycled()) {
                                        scaled.recycle();
                                    }
                                });
                            });
                            return;
                        }
                    }
                    Bitmap owned = toOwnedBitmap(resource, 512);
                    if (owned != null) {
                        applySlotBitmap(slot, owned, gen, item);
                    }
                }

                @Override
                public void onLoadCleared(@Nullable Drawable placeholder) {
                }

                @Override
                public void onLoadFailed(@Nullable Drawable errorDrawable) {
                    Bitmap owned = toOwnedBitmap(new MeeTuneCover(slot.item.title), 256);
                    if (owned != null) applySlotBitmap(slot, owned, gen, item);
                }
            };
            slot.target = target;
            Glide.with(mAppContext).asDrawable().load(url).into(target);
        }

        private static final java.util.concurrent.ExecutorService REFLECTION_EXEC =
                java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "carousel-reflection"));

        private void applySlotBitmap(Slot slot, Bitmap bmp, long gen, MusicApi.Item item) {
            if (mBindGeneration != gen || !mSlots.contains(slot) || slot.item != item) {
                return;
            }
            slot.bitmap = bmp;
            slot.loaded = true;
            slot.aspect = bmp.getHeight() > 0 ? Math.max(0.5f, Math.min(2.0f, (float) bmp.getWidth() / bmp.getHeight())) : 1.0f;
            slot.placeholderColor = 0xFF1A1A1A;
            recomputeStrip();
            emitAmbient(true, false);
            startLoop();
            REFLECTION_EXEC.execute(() -> {
                if (bmp.isRecycled()) return;
                int avgColor = sampleAverageColor(bmp);
                Bitmap reflection = createReflectionBitmap(bmp);
                post(() -> {
                    if (mBindGeneration == gen && mSlots.contains(slot) && slot.item == item && slot.bitmap == bmp) {
                        slot.placeholderColor = avgColor;
                        if (reflection != null) {
                            slot.reflectionBitmap = reflection;
                        }
                        if (isAttachedToWindow()) {
                            invalidate();
                        }
                    } else if (reflection != null && !reflection.isRecycled()) {
                        reflection.recycle();
                    }
                });
            });
        }

        private void recomputeStrip() {
            int w = getWidth();
            int h = getHeight();
            if (h <= 0 || mSlots.isEmpty()) return;
            float cardH = h * CARD_HEIGHT_FRAC;
            float gapPx = GAP_DP * mDensity;
            int prevIdx = mSlots.isEmpty() ? 0 : Math.max(0, Math.min(mSlots.size() - 1,
                    mLoop > 0f ? nearest(mPos) : 0));
            float oldCenter = prevIdx < mSlots.size() ? mSlots.get(prevIdx).center : 0f;
            float deltaFromCenter = mLoop > 0f ? mPos - oldCenter : 0f;

            float offset = 0f;
            for (int i = 0; i < mSlots.size(); i++) {
                Slot s = mSlots.get(i);
                s.w = cardH * s.aspect;
                s.center = offset + s.w * 0.5f;
                offset += s.w + gapPx;
            }
            float prevLoop = mLoop;
            mLoop = Math.max(1f, offset);
            if (prevLoop > 0f && prevIdx < mSlots.size()) {
                mPos = mSlots.get(prevIdx).center + deltaFromCenter;
                if (mMode == MODE_IDLE) mGoal = mSlots.get(prevIdx).center;
            }
            positionCaptions(w, h, cardH, 1f);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            mEffectApplied = false;
            recomputeStrip();
            if (oldw == 0 && !mSlots.isEmpty()) {
                mPos = mSlots.get(0).center;
                mGoal = mPos;
                emitAmbient(false, false);
            }
            startLoop();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            ensureAllArtLoaded();
            if (isAnimating()) {
                startLoop();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            mBindGeneration++;
            stopLoop();
            clearGlideTargets();
            if (mVelocity != null) {
                mVelocity.recycle();
                mVelocity = null;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setRenderEffect(null);
            }
            super.onDetachedFromWindow();
        }

        private boolean isAnimating() {
            if (mSlots.isEmpty()) return false;
            if (mDragging || mMode == MODE_SPRING || mIntroRunning) return true;
            if (mEnergy > 0.002f) return true;
            if (Math.abs(mFocusT - mFocusTarget) > 0.002f || Math.abs(mFocusV) > 0.01f) return true;
            for (int i = 0; i < mSlots.size(); i++) {
                if (mSlots.get(i).loaded && mSlots.get(i).ready < 0.999f) return true;
            }
            return false;
        }

        private void startLoop() {
            if (!mLoopScheduled && isAttachedToWindow()) {
                mLoopScheduled = true;
                mLastFrameNs = 0L;
                postOnAnimation(mFrameTick);
            }
        }

        private void stopLoop() {
            mLoopScheduled = false;
            removeCallbacks(mFrameTick);
            mLastFrameNs = 0L;
        }

        private final Runnable mFrameTick = new Runnable() {
            @Override
            public void run() {
                mLoopScheduled = false;
                if (!isAttachedToWindow()) return;
                long now = System.nanoTime();
                float dt = mLastFrameNs == 0L ? (1f / 60f) : Math.min(0.05f, Math.max(0f, (now - mLastFrameNs) / 1_000_000_000f));
                mLastFrameNs = now;

                stepSimulation(dt);
                applyLensRenderEffect();
                invalidate();

                if (isAnimating()) {
                    mLoopScheduled = true;
                    postOnAnimation(this);
                } else {
                    mLastFrameNs = 0L;
                }
            }
        };

        private void stepSimulation(float dt) {
            if (mSlots.isEmpty() || getWidth() <= 0 || getHeight() <= 0) return;

            // Bloom intro
            if (mIntroRunning) {
                mIntroT = Math.min(1f, mIntroT + dt / INTRO_DURATION_S);
                if (mIntroT >= 1f) {
                    mIntroRunning = false;
                    mIntroDone = true;
                }
            }

            // Cover fade-in over 0.45s
            for (int i = 0; i < mSlots.size(); i++) {
                Slot s = mSlots.get(i);
                if (s.loaded && s.ready < 1f) {
                    s.ready = Math.min(1f, s.ready + dt / READY_FADE_S);
                }
            }

            // 240Hz fixed sub-stepping for strip spring + focus spring
            mAccumulator += dt;
            int guard = 0;
            while (mAccumulator >= SUB_STEP && guard++ < 16) {
                mAccumulator -= SUB_STEP;
                if (mMode == MODE_SPRING) {
                    float a = SPRING_STIFFNESS * (mGoal - mPos) - SPRING_DAMPING * mVel;
                    mVel += a * SUB_STEP;
                    mPos += mVel * SUB_STEP;
                    if (Math.abs(mGoal - mPos) < 0.35f * mDensity && Math.abs(mVel) < 2.0f * mDensity) {
                        mPos = mGoal;
                        mVel = 0f;
                        mMode = MODE_IDLE;
                        if (mFocusPendingIdx >= 0) {
                            int targetIdx = mFocusPendingIdx;
                            mFocusPendingIdx = -1;
                            if (nearest(mPos) == targetIdx) {
                                openFocus(targetIdx);
                            }
                        }
                    }
                }
                if (Math.abs(mFocusTarget - mFocusT) > 0.0005f || Math.abs(mFocusV) > 0.005f) {
                    float fa = FOCUS_STIFFNESS * (mFocusTarget - mFocusT) - FOCUS_DAMPING * mFocusV;
                    mFocusV += fa * SUB_STEP;
                    mFocusT += mFocusV * SUB_STEP;
                    if (Math.abs(mFocusTarget - mFocusT) < 0.001f && Math.abs(mFocusV) < 0.01f) {
                        mFocusT = mFocusTarget;
                        mFocusV = 0f;
                        if (mFocusTarget == 0f) mFocusIdx = -1;
                    }
                }
            }

            // Velocity squeeze smoothing (0.07s rise / 0.35s decay), density-normalized
            float travel = mMode == MODE_IDLE && !mDragging ? 0f : Math.abs(mVel);
            float energyTarget = Math.min(travel / (2600f * mDensity), 1f);
            float rate = energyTarget > mEnergy
                    ? (1f - (float) Math.exp(-dt / 0.07f))
                    : (1f - (float) Math.exp(-dt / 0.35f));
            mEnergy += (energyTarget - mEnergy) * rate;
            if (energyTarget == 0f && mEnergy < 0.002f) mEnergy = 0f;

            // Active index tracking + title caption
            int cur = nearest(mPos);
            if (cur != mLastActiveTickIdx) {
                mLastActiveTickIdx = cur;
                if (mDragging) Haptics.tick(this);
                updateCaptions(cur, true);
            } else {
                updateCaptions(cur, false);
            }
            emitAmbient(false, false);
        }

        private void applyLensRenderEffect() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || mShaderFailed || mLensShader == null
                    || !com.newtube.mobile.ui.common.DevicePerformancePolicy.allowAgslShaders(getContext())) {
                if (mEffectApplied && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRenderEffect(null);
                    mEffectApplied = false;
                }
                return;
            }
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float introStrength = mIntroDone ? 1f : easeInOut(clamp01((mIntroT - 0.2f) / 0.8f));
            float introSceneAlpha = mIntroDone ? 1f : easeOut(clamp01(mIntroT / 0.25f));
            float focusEase = clamp01(mFocusT);
            float strength = introStrength * (1f - focusEase);

            if (strength <= 0.001f && introSceneAlpha >= 0.999f) {
                if (mEffectApplied) {
                    setRenderEffect(null);
                    mEffectApplied = false;
                }
                return;
            }

            float halfW = (LENS_WIDTH * w) * 0.5f;
            float halfH = (LENS_HEIGHT * w) * 0.5f;
            float inner = Math.max(4f * mDensity, REACH * (halfW + halfH) * 0.5f);
            float outer = inner * 1.6f;
            float flow = BEND * (halfW + halfH) * 0.45f;

            mLensShader.setFloatUniform("uResolution", (float) w, (float) h);
            mLensShader.setFloatUniform("uCenter", w * 0.5f, h * HOME_Y_FRAC);
            mLensShader.setFloatUniform("uHalf", halfW, halfH);
            mLensShader.setFloatUniform("uAngle", (float) Math.toRadians(TILT_DEG));
            mLensShader.setFloatUniform("uExponent", EXPONENT);
            mLensShader.setFloatUniform("uInner", inner);
            mLensShader.setFloatUniform("uOuter", outer);
            mLensShader.setFloatUniform("uFlow", flow);
            mLensShader.setFloatUniform("uCurl", CURL);
            mLensShader.setFloatUniform("uDispersion", DISPERSION * 0.12f);
            mLensShader.setFloatUniform("uStrength", strength);
            mLensShader.setFloatUniform("uSceneAlpha", introSceneAlpha);

            setRenderEffect(RenderEffect.createRuntimeShaderEffect(mLensShader, "tScene"));
            mEffectApplied = true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0 || mSlots.isEmpty()) return;

            if (mLoop <= 0f) recomputeStrip();
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || mShaderFailed) {
                float sceneAlpha = mIntroDone ? 1f : easeOut(clamp01(mIntroT / 0.25f));
                setAlpha(sceneAlpha);
            } else if (!mEffectApplied && isAnimating()) {
                applyLensRenderEffect();
            }

            float cardH = h * CARD_HEIGHT_FRAC;
            float shrink = 1f - SQUEEZE * mEnergy;
            float focusEase = clamp01(mFocusT);
            float focusScale = 1f;
            float focusLift = 1f;
            if (mFocusIdx >= 0 && mFocusIdx < mSlots.size()) {
                float focusW = Math.max(1f, mSlots.get(mFocusIdx).w);
                float maxFocusScale = Math.max(1f, Math.min(1.35f,
                        Math.min((h * 0.72f) / Math.max(1f, cardH), (w * 0.86f) / focusW)));
                focusScale = 1f + (maxFocusScale - 1f) * focusEase;
                focusLift = focusScale;
            }
            positionCaptions(w, h, cardH, focusLift);

            float cx = w * 0.5f;
            float cy = h * HOME_Y_FRAC;
            mSorted.clear();
            for (int i = 0; i < mSlots.size(); i++) {
                Slot s = mSlots.get(i);
                float baseRel = wrap(s.center - mPos + mLoop * 0.5f, mLoop) - mLoop * 0.5f;
                float rel = baseRel;
                float alpha = 1f;
                float scale = shrink;

                if (!mIntroDone) {
                    float delay = Math.min(Math.abs(baseRel) / Math.max(1f, w * 0.6f), 1f) * 0.25f;
                    float local = easeOut(clamp01((mIntroT - delay) / 0.55f));
                    alpha *= local;
                    scale *= 0.92f + 0.08f * local;
                }

                if (focusEase > 0.001f && mFocusIdx >= 0) {
                    if (i == mFocusIdx) {
                        scale *= focusScale;
                    } else {
                        rel += (rel >= 0f ? 1f : -1f) * focusEase * w * 0.7f;
                        alpha *= (1f - focusEase);
                    }
                }

                s.rel = rel;
                s.drawW = s.w * scale;
                s.drawH = cardH * scale;
                s.drawX = cx + rel - s.drawW * 0.5f;
                s.drawY = cy - s.drawH * 0.5f;
                s.drawAlpha = alpha;
                if (alpha > 0.004f && s.drawX + s.drawW >= -w * 0.25f && s.drawX <= w * 1.25f) {
                    mSorted.add(s);
                }
            }

            Collections.sort(mSorted, (a, b) -> Float.compare(Math.abs(b.rel), Math.abs(a.rel)));

            for (int i = 0; i < mSorted.size(); i++) {
                Slot s = mSorted.get(i);
                drawCard(canvas, s, w);
            }
        }

        private void drawCard(Canvas canvas, Slot s, int stageWidth) {
            int save = canvas.save();
            mClipRect.set(s.drawX, s.drawY, s.drawX + s.drawW, s.drawY + s.drawH);
            canvas.clipRect(mClipRect);

            int baseAlpha = Math.round(255f * s.drawAlpha);
            if (s.bitmap == null || s.ready < 0.999f) {
                float corner = 20f * mDensity;
                mCardPaint.setColor(0xFF1A1A1E);
                mCardPaint.setAlpha(baseAlpha);
                canvas.drawRoundRect(mClipRect, corner, corner, mCardPaint);
                int tintAlpha = Math.round(0x33 * s.drawAlpha);
                if (tintAlpha > 0) {
                    mCardPaint.setColor(s.placeholderColor);
                    mCardPaint.setAlpha(tintAlpha);
                    canvas.drawRoundRect(mClipRect, corner, corner, mCardPaint);
                }
            }

            if (s.bitmap != null && s.ready > 0.002f) {
                int bw = s.bitmap.getWidth();
                int bh = s.bitmap.getHeight();
                if (bw > 0 && bh > 0) {
                    float coverScale = Math.max(s.drawW / bw, s.drawH / bh) * IMAGE_ZOOM;
                    float drawnImgW = bw * coverScale;
                    float drawnImgH = bh * coverScale;
                    float shiftNorm = clamp(s.rel / Math.max(1f, stageWidth * 0.75f), -1f, 1f);
                    float maxShiftPx = Math.max(0f, (drawnImgW - s.drawW) * 0.5f);
                    float dx = s.drawX + (s.drawW - drawnImgW) * 0.5f - shiftNorm * maxShiftPx;
                    float dy = s.drawY + (s.drawH - drawnImgH) * 0.5f;

                    mImageMatrix.reset();
                    mImageMatrix.setScale(coverScale, coverScale);
                    mImageMatrix.postTranslate(dx, dy);
                    mBitmapPaint.setAlpha(Math.round(255f * s.drawAlpha * s.ready));
                    canvas.drawBitmap(s.bitmap, mImageMatrix, mBitmapPaint);
                }
            }
            canvas.restoreToCount(save);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (mSlots.isEmpty()) return false;
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    float cardH = getHeight() * CARD_HEIGHT_FRAC;
                    float homeY = getHeight() * HOME_Y_FRAC;
                    float bandHalf = cardH * (mFocusOpen ? 0.85f : 0.65f);
                    if (event.getY() < homeY - bandHalf || event.getY() > homeY + bandHalf) {
                        return false;
                    }
                    skipIntro();
                    mDownX = event.getX();
                    mDownY = event.getY();
                    mAnchorX = mDownX;
                    mAnchorPos = mPos;
                    mDragging = false;
                    mAxisLocked = false;
                    if (mVelocity != null) mVelocity.recycle();
                    mVelocity = VelocityTracker.obtain();
                    mVelocity.addMovement(event);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (mVelocity != null) mVelocity.addMovement(event);
                    float dx = event.getX() - mDownX;
                    float dy = event.getY() - mDownY;
                    if (!mAxisLocked) {
                        if (Math.abs(dy) > mTouchSlopPx && Math.abs(dy) >= Math.abs(dx)) {
                            mAxisLocked = true;
                            mDragging = false;
                            if (mVelocity != null) {
                                mVelocity.recycle();
                                mVelocity = null;
                            }
                            if (mFocusOpen) closeFocus();
                            return false;
                        }
                        if (Math.abs(dx) > mTouchSlopPx && Math.abs(dx) > Math.abs(dy) * 1.35f) {
                            mAxisLocked = true;
                            mDragging = true;
                            mMode = MODE_DRAG;
                            mFocusPendingIdx = -1;
                            mAnchorX = event.getX();
                            mAnchorPos = mPos;
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                            if (mFocusOpen) closeFocus();
                            startLoop();
                        }
                    }
                    if (mDragging) {
                        mPos = mAnchorPos - (event.getX() - mAnchorX);
                        mGoal = mPos;
                        if (mVelocity != null) {
                            mVelocity.computeCurrentVelocity(1000);
                            mVel = -mVelocity.getXVelocity();
                        }
                        emitAmbient(false, false);
                        startLoop();
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    float vx = 0f;
                    if (mVelocity != null) {
                        mVelocity.addMovement(event);
                        mVelocity.computeCurrentVelocity(1000);
                        vx = mVelocity.getXVelocity();
                        mVelocity.recycle();
                        mVelocity = null;
                    }
                    if (mDragging) {
                        mDragging = false;
                        mMode = MODE_SPRING;
                        mVel = action == MotionEvent.ACTION_UP ? -vx : 0f;
                        int curIdx = nearest(mPos);
                        float avgStep = (curIdx >= 0 && curIdx < mSlots.size())
                                ? mSlots.get(curIdx).w + GAP_DP * mDensity
                                : getHeight() * CARD_HEIGHT_FRAC + GAP_DP * mDensity;
                        int maxCards = Math.abs(mVel) > 2200f * mDensity ? 3 : 2;
                        float maxTravel = maxCards * avgStep;
                        float delta = clamp(mVel * 0.16f, -maxTravel, maxTravel);
                        float land = snapPoint(mPos + delta);
                        mGoal = land;
                        if (Math.abs(mVel) > 480f * mDensity && nearest(land) == curIdx) {
                            step(mVel > 0f ? 1 : -1);
                        }
                        startLoop();
                    } else if (action == MotionEvent.ACTION_UP) {
                        handleTap(event.getX(), event.getY());
                    } else if (mFocusOpen) {
                        closeFocus();
                    }
                    return true;
            }
            return super.onTouchEvent(event);
        }

        private void handleTap(float x, float y) {
            if (mSlots.isEmpty()) return;
            if (mFocusOpen) {
                if (mFocusIdx >= 0 && mFocusIdx < mSlots.size()) {
                    Slot focused = mSlots.get(mFocusIdx);
                    if (x >= focused.drawX && x <= focused.drawX + focused.drawW
                            && y >= focused.drawY && y <= focused.drawY + focused.drawH) {
                        Haptics.click(this);
                        MusicApi.Item chosen = focused.item;
                        closeFocus();
                        if (mOnSelect != null) mOnSelect.onSelect(chosen, new ArrayList<>(mBoundItems));
                        return;
                    }
                }
                closeFocus();
                return;
            }

            // Front-to-back hit test
            List<Integer> order = new ArrayList<>(mSlots.size());
            for (int i = 0; i < mSlots.size(); i++) order.add(i);
            Collections.sort(order, (a, b) -> Float.compare(Math.abs(mSlots.get(a).rel), Math.abs(mSlots.get(b).rel)));
            int hitIdx = -1;
            for (int idx : order) {
                Slot s = mSlots.get(idx);
                if (s.drawAlpha > 0.05f && x >= s.drawX && x <= s.drawX + s.drawW
                        && y >= s.drawY && y <= s.drawY + s.drawH) {
                    hitIdx = idx;
                    break;
                }
            }
            if (hitIdx < 0) return;

            int centered = nearest(mPos);
            if (hitIdx == centered) {
                Haptics.click(this);
                openFocus(hitIdx);
            } else {
                Haptics.tick(this);
                Slot target = mSlots.get(hitIdx);
                float rel = wrap(target.center - mPos + mLoop * 0.5f, mLoop) - mLoop * 0.5f;
                mGoal = mPos + rel;
                mMode = MODE_SPRING;
                mFocusPendingIdx = hitIdx;
                startLoop();
            }
        }

        private void forceEmitAmbient(boolean animateTransition) {
            emitAmbient(animateTransition, true);
        }

        private void emitAmbient(boolean animateTransition, boolean force) {
            AmbientListener listener = mAmbientListener;
            if (listener == null) return;
            int n = mSlots.size();
            if (n == 0) {
                if (force || !mHasAmbEmission || mLastAmbCurIdx != -1) {
                    mHasAmbEmission = true;
                    mLastAmbCurIdx = -1;
                    mLastAmbNbrIdx = -1;
                    mLastAmbCurBmp = null;
                    mLastAmbNbrBmp = null;
                    mLastAmbBlend = 0f;
                    mLastAmbShiftPx = 0f;
                    listener.onAmbientUpdate(null, null, 0f, 0f, animateTransition);
                }
                return;
            }
            int curIdx = nearest(mPos);
            Slot cur = mSlots.get(curIdx);
            float baseRel = mLoop > 0f
                    ? wrap(cur.center - mPos + mLoop * 0.5f, mLoop) - mLoop * 0.5f
                    : 0f;
            int nbrIdx = n == 1 ? curIdx : (baseRel > 0f ? (curIdx - 1 + n) % n : (curIdx + 1) % n);
            Slot nbr = mSlots.get(nbrIdx);
            float defaultStep = getHeight() > 0 ? getHeight() * CARD_HEIGHT_FRAC : 210f * mDensity;
            float curW = cur.w > 0f ? cur.w : defaultStep;
            float nbrW = nbr.w > 0f ? nbr.w : defaultStep;
            float slotSpacing = Math.max(1f, 0.5f * (curW + nbrW) + GAP_DP * mDensity);
            float blend = clamp01(Math.abs(baseRel) / slotSpacing);
            float shiftPx = baseRel;

            Bitmap primary = cur.reflectionBitmap;
            Bitmap neighbor = nbr.reflectionBitmap;

            if (!force && mHasAmbEmission
                    && curIdx == mLastAmbCurIdx
                    && nbrIdx == mLastAmbNbrIdx
                    && primary == mLastAmbCurBmp
                    && neighbor == mLastAmbNbrBmp
                    && Math.abs(blend - mLastAmbBlend) < 0.002f
                    && Math.abs(shiftPx - mLastAmbShiftPx) < 0.25f) {
                return;
            }

            mHasAmbEmission = true;
            mLastAmbCurIdx = curIdx;
            mLastAmbNbrIdx = nbrIdx;
            mLastAmbCurBmp = primary;
            mLastAmbNbrBmp = neighbor;
            mLastAmbBlend = blend;
            mLastAmbShiftPx = shiftPx;
            listener.onAmbientUpdate(primary, neighbor, blend, shiftPx, animateTransition);
        }

        private void skipIntro() {
            if (mIntroRunning) {
                mIntroT = 1f;
                mIntroRunning = false;
                mIntroDone = true;
                startLoop();
            }
        }

        private void openFocus(int idx) {
            if (idx < 0 || idx >= mSlots.size()) return;
            mFocusIdx = idx;
            mFocusPendingIdx = -1;
            mFocusOpen = true;
            mFocusTarget = 1f;
            updateCaptions(idx, false);
            startLoop();
        }

        private void closeFocus() {
            mFocusOpen = false;
            mFocusPendingIdx = -1;
            mFocusTarget = 0f;
            updateCaptions(nearest(mPos), false);
            startLoop();
        }

        private int nearest(float at) {
            if (mSlots.isEmpty()) return 0;
            int best = 0;
            float bestDist = Float.MAX_VALUE;
            for (int i = 0; i < mSlots.size(); i++) {
                float d = Math.abs(wrap(mSlots.get(i).center - at + mLoop * 0.5f, mLoop) - mLoop * 0.5f);
                if (d < bestDist) {
                    bestDist = d;
                    best = i;
                }
            }
            return best;
        }

        private float snapPoint(float at) {
            if (mSlots.isEmpty()) return at;
            int idx = nearest(at);
            float rel = wrap(mSlots.get(idx).center - at + mLoop * 0.5f, mLoop) - mLoop * 0.5f;
            return at + rel;
        }

        private void step(int dir) {
            if (mSlots.isEmpty()) return;
            int count = mSlots.size();
            int cur = nearest(mPos);
            int next = ((cur + dir) % count + count) % count;
            float rel = wrap(mSlots.get(next).center - mPos + mLoop * 0.5f, mLoop) - mLoop * 0.5f;
            if (dir > 0 && rel <= 0f) rel += mLoop;
            if (dir < 0 && rel >= 0f) rel -= mLoop;
            mGoal = mPos + rel;
            mMode = MODE_SPRING;
            startLoop();
        }
    }

    // ------------------------------------------------------------------------- helpers

    private static float wrap(float value, float loop) {
        if (loop <= 0f) return 0f;
        float r = value % loop;
        return r < 0f ? r + loop : r;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float easeOut(float t) {
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }

    private static float easeInOut(float t) {
        return t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3) * 0.5f;
    }

    @Nullable
    private static Bitmap scaleDownBitmap(Bitmap src, int maxSidePx) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        float scale = Math.min(1f, (float) maxSidePx / Math.max(w, h));
        int tw = Math.max(1, Math.round(w * scale));
        int th = Math.max(1, Math.round(h * scale));
        return Bitmap.createScaledBitmap(src, tw, th, true);
    }

    @Nullable
    private static Bitmap toOwnedBitmap(@Nullable Drawable d, int maxSidePx) {
        if (d == null) return null;
        int w = d.getIntrinsicWidth();
        int h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) {
            w = maxSidePx;
            h = maxSidePx;
        }
        float scale = Math.min(1f, (float) maxSidePx / Math.max(w, h));
        int tw = Math.max(1, Math.round(w * scale));
        int th = Math.max(1, Math.round(h * scale));
        Bitmap bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        android.graphics.Rect old = d.copyBounds();
        d.setBounds(0, 0, tw, th);
        d.draw(c);
        d.setBounds(old);
        return bmp;
    }

    @Nullable
    private static Bitmap createReflectionBitmap(Bitmap src) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return null;

        int crop = Math.min(sw, sh);
        int left = (sw - crop) / 2;
        int top = (sh - crop) / 2;
        int size = REFLECTION_SIZE_PX;

        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        android.graphics.Rect srcRect = new android.graphics.Rect(left, top, left + crop, top + crop);
        android.graphics.Rect dstRect = new android.graphics.Rect(0, 0, size, size);
        canvas.drawBitmap(src, srcRect, dstRect, p);

        int[] px = new int[size * size];
        int[] tmp = new int[size * size];
        out.getPixels(px, 0, size, 0, 0, size, size);
        for (int pass = 0; pass < REFLECTION_BLUR_PASSES; pass++) {
            boxBlurPass(px, tmp, size, size, 1, size, REFLECTION_BLUR_RADIUS);
            boxBlurPass(tmp, px, size, size, size, 1, REFLECTION_BLUR_RADIUS);
        }
        out.setPixels(px, 0, size, 0, 0, size, size);
        return out;
    }

    private static void boxBlurPass(int[] src, int[] dst, int len, int lines, int step, int stride, int radius) {
        for (int line = 0; line < lines; line++) {
            int base = line * stride;
            for (int i = 0; i < len; i++) {
                int r = 0;
                int g = 0;
                int b = 0;
                int count = 0;
                int kStart = Math.max(0, i - radius);
                int kEnd = Math.min(len - 1, i + radius);
                for (int k = kStart; k <= kEnd; k++) {
                    int c = src[base + k * step];
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                    count++;
                }
                dst[base + i * step] = 0xFF000000
                        | ((r / count) << 16)
                        | ((g / count) << 8)
                        | (b / count);
            }
        }
    }

    private static int sampleAverageColor(Bitmap bmp) {
        Bitmap tiny = Bitmap.createScaledBitmap(bmp, 8, 8, true);
        int[] px = new int[64];
        tiny.getPixels(px, 0, 8, 0, 0, 8, 8);
        if (tiny != bmp) tiny.recycle();
        long r = 0, g = 0, b = 0;
        for (int c : px) {
            r += Color.red(c);
            g += Color.green(c);
            b += Color.blue(c);
        }
        return Color.rgb((int) (r / 64), (int) (g / 64), (int) (b / 64));
    }
}
