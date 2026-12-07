package com.newtube.mobile.ui.meetune;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.liskovsoft.smartyoutubetv2.tv.R;

/**
 * Real-time zoomed artwork reflection Ambient Mode backdrop for Music Home.
 * Renders two coordinated optical layers inside @id/meetune_blur (GlassSource):
 * 1) Zoomed (~1.20x), pre-blurred artwork reflection blooming behind status bar, header, and chips
 *    with ~18% top-edge status bar scrim and ~1.28x vibrance at ~0.52-0.62 peak luminance.
 * 2) Connected backlight envelope wrapping the Hero Carousel card and its caption below,
 *    dissolving smoothly via a quintic envelope to exact #000000 above the next shelf.
 *
 * Uses API 33+ AGSL RuntimeShader with bilinear BitmapShader inputs and triangular OLED micro-dither,
 * plus an equivalent dual-bitmap Canvas + ColorMatrixColorFilter fallback for API < 33.
 * Strictly event-driven (zero continuous animation loop -> zero idle GPU cost).
 */
public final class MusicHomeAmbientView extends View {
    private static final long CROSSFADE_MS = 350L;
    private static final float ZOOM_SCALE = 1.20f;
    private static final float PARALLAX_FACTOR = 0.25f;
    private static final float VIBRANCE = 1.28f;
    private static final Interpolator EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    private static final String REFLECTION_AGSL =
            "uniform shader uCurrentArt;\n"
            + "uniform shader uNeighborArt;\n"
            + "uniform shader uPrevArt;\n"
            + "uniform float2 uResolution;\n"
            + "uniform float2 uCurrentSize;\n"
            + "uniform float2 uNeighborSize;\n"
            + "uniform float2 uPrevSize;\n"
            + "uniform float uSwipeBlend;\n"
            + "uniform float uCrossMix;\n"
            + "uniform float uDragShift;\n"
            + "uniform float uSlotStep;\n"
            + "uniform float uCardCenterY;\n"
            + "uniform float uCardHalfW;\n"
            + "uniform float uCardHalfH;\n"
            + "uniform float uSpillPx;\n"
            + "uniform float uCaptionY;\n"
            + "uniform float uTopScrimY;\n"
            + "uniform float uFadeEndY;\n"
            + "uniform float uAlpha;\n"
            + "\n"
            + "float quintic(float t) {\n"
            + "    t = clamp(t, 0.0, 1.0);\n"
            + "    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);\n"
            + "}\n"
            + "\n"
            + "float3 igNoiseDither(float2 p) {\n"
            + "    float n1 = fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715))));\n"
            + "    float n2 = fract(52.9829189 * fract(dot(p + float2(1.0, 1.0), float2(0.06711056, 0.00583715))));\n"
            + "    return float3((n1 - n2) * (1.5 / 255.0));\n"
            + "}\n"
            + "\n"
            + "float3 sampleBlurredArt(shader tex, float2 texSize, float2 fragCoord, float2 centerPx, float spanPx, float shiftX) {\n"
            + "    float2 p = float2(fragCoord.x - shiftX, fragCoord.y) - centerPx;\n"
            + "    float2 uv = clamp(p / spanPx + float2(0.5), float2(0.01), float2(0.99));\n"
            + "    half4 s = tex.eval(uv * max(texSize, float2(1.0)));\n"
            + "    return float3(s.rgb);\n"
            + "}\n"
            + "\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    if (uAlpha <= 0.004 || fragCoord.y >= uFadeEndY) {\n"
            + "        return half4(0.0);\n"
            + "    }\n"
            + "    float2 res = max(uResolution, float2(1.0));\n"
            + "    float fadeSpan = max(uFadeEndY, 1.0);\n"
            + "    float yn = clamp(fragCoord.y / fadeSpan, 0.0, 1.0);\n"
            + "\n"
            + "    float2 centerPx = float2(res.x * 0.5, uCardCenterY * 0.64);\n"
            + "    float spanPx = max(res.x, fadeSpan * 0.92) * 1.20;\n"
            + "\n"
            + "    float curShiftX = uDragShift * 0.25;\n"
            + "    float nbrSignedStep = uDragShift > 0.0 ? -uSlotStep : uSlotStep;\n"
            + "    float nbrShiftX = (uDragShift + nbrSignedStep) * 0.25;\n"
            + "\n"
            + "    float3 curRgb = sampleBlurredArt(uCurrentArt, uCurrentSize, fragCoord, centerPx, spanPx, curShiftX);\n"
            + "    float3 rgb = curRgb;\n"
            + "    if (uSwipeBlend > 0.001) {\n"
            + "        float3 nbrRgb = sampleBlurredArt(uNeighborArt, uNeighborSize, fragCoord, centerPx, spanPx, nbrShiftX);\n"
            + "        rgb = mix(curRgb, nbrRgb, clamp(uSwipeBlend, 0.0, 1.0));\n"
            + "    }\n"
            + "    if (uCrossMix < 0.999) {\n"
            + "        float3 prevRgb = sampleBlurredArt(uPrevArt, uPrevSize, fragCoord, centerPx, spanPx, 0.0);\n"
            + "        rgb = mix(prevRgb, rgb, clamp(uCrossMix, 0.0, 1.0));\n"
            + "    }\n"
            + "\n"
            + "    // Vibrance (~1.28x) + gentle shadow lift for dark covers\n"
            + "    float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));\n"
            + "    rgb = clamp(mix(float3(luma), rgb, 1.28), 0.0, 1.0);\n"
            + "    rgb = pow(max(rgb, float3(0.001)), float3(0.88));\n"
            + "\n"
            + "    // Layer 1: Luminous canopy + subtle ~18% top status-bar scrim\n"
            + "    float canopyGain = 0.55 - 0.11 * smoothstep(0.05, 0.85, yn);\n"
            + "    float topScrim = 1.0 - 0.18 * (1.0 - smoothstep(0.0, max(uTopScrimY, 24.0), fragCoord.y));\n"
            + "\n"
            + "    // Layer 2: Connected card + caption backlight halo\n"
            + "    float centerX = res.x * 0.5 + uDragShift * 0.14;\n"
            + "    float haloRx = max(uCardHalfW + uSpillPx, 64.0);\n"
            + "    float haloRy = max(uCardHalfH + uSpillPx * 0.85, 64.0);\n"
            + "    float dxCard = (fragCoord.x - centerX) / haloRx;\n"
            + "    float dyCard = (fragCoord.y - uCardCenterY) / haloRy;\n"
            + "    float cardGlow = exp(-(dxCard * dxCard + dyCard * dyCard) * 1.40);\n"
            + "\n"
            + "    float dxCap = (fragCoord.x - centerX) / (haloRx * 0.82);\n"
            + "    float dyCap = (fragCoord.y - uCaptionY) / max(uSpillPx * 0.95, 36.0);\n"
            + "    float capGlow = exp(-(dxCap * dxCap + dyCap * dyCap) * 1.50) * 0.62;\n"
            + "\n"
            + "    float backlight = max(cardGlow, capGlow);\n"
            + "    float3 litRgb = rgb * (canopyGain * topScrim + backlight * 0.26);\n"
            + "    litRgb = clamp(litRgb, 0.0, 0.64);\n"
            + "\n"
            + "    float tailStart = max(uCardCenterY * 0.62, fadeSpan * 0.45);\n"
            + "    float envelope = quintic((uFadeEndY - fragCoord.y) / max(uFadeEndY - tailStart, 1.0));\n"
            + "\n"
            + "    float vis = envelope * uAlpha;\n"
            + "    float3 outRgb = litRgb * vis;\n"
            + "    outRgb = clamp(outRgb + igNoiseDither(fragCoord) * smoothstep(0.0, 0.04, vis), 0.0, 1.0);\n"
            + "    return half4(half3(outRgb), half(vis));\n"
            + "}\n";

    private final float mDensity;
    private final int mBgColor;
    private final Paint mShaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    @Nullable
    private RuntimeShader mShader;
    private boolean mShaderFailed;

    @Nullable private Bitmap mCurrentArt;
    @Nullable private Bitmap mNeighborArt;
    @Nullable private Bitmap mPrevArt;

    @Nullable private BitmapShader mCurrentShader;
    @Nullable private BitmapShader mNeighborShader;
    @Nullable private BitmapShader mPrevShader;

    private float mSwipeBlend;
    private float mCrossMix = 1f;
    private float mFadeInAlpha = 0f;
    private float mScrollAlpha = 1f;
    private float mChipAlpha = 1f;

    private float mDragShiftPx;
    private float mCardCenterY;
    private float mCardHeight;
    private float mFadeEndY;
    private float mTopScrimY;

    @Nullable
    private ValueAnimator mCrossAnim;
    @Nullable
    private ValueAnimator mFadeAnim;

    // API < 33 Canvas fallback helpers (reused, zero per-frame allocations)
    private final Paint mFallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint mMaskPaint = new Paint();
    private final Rect mSrcRect = new Rect();
    private final RectF mDstRect = new RectF();
    private boolean mMasksDirty = true;
    @Nullable private Shader mScrimShader;
    @Nullable private Shader mBottomMaskShader;
    private float mLastMaskBottom = -1f;

    public MusicHomeAmbientView(@NonNull Context context) {
        this(context, null);
    }

    public MusicHomeAmbientView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public MusicHomeAmbientView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mDensity = context.getResources().getDisplayMetrics().density;
        mBgColor = ContextCompat.getColor(context, R.color.mobile_color_background);
        mTopScrimY = 56f * mDensity;
        mCardHeight = 230f * mDensity;
        mCardCenterY = 365f * mDensity;
        mFadeEndY = 540f * mDensity;

        ColorMatrix sat = new ColorMatrix();
        sat.setSaturation(VIBRANCE);
        ColorMatrix dim = new ColorMatrix();
        dim.setScale(0.60f, 0.60f, 0.60f, 1f);
        sat.postConcat(dim);
        mFallbackPaint.setColorFilter(new ColorMatrixColorFilter(sat));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                mShader = new RuntimeShader(REFLECTION_AGSL);
            } catch (RuntimeException e) {
                mShaderFailed = true;
            }
        }
    }

    public void setHeroBounds(float cardCenterY, float cardHeight, float fadeEndY) {
        float safeCardH = Math.max(80f * mDensity, cardHeight);
        float safeCenterY = Math.max(safeCardH * 0.5f, cardCenterY);
        float safeFadeEnd = Math.max(safeCenterY + safeCardH * 0.5f + 24f * mDensity, fadeEndY);
        if (Math.abs(mCardCenterY - safeCenterY) < 0.5f
                && Math.abs(mCardHeight - safeCardH) < 0.5f
                && Math.abs(mFadeEndY - safeFadeEnd) < 0.5f) {
            return;
        }
        mCardCenterY = safeCenterY;
        mCardHeight = safeCardH;
        mFadeEndY = safeFadeEnd;
        mMasksDirty = true;
        if (effectiveAlpha() > 0.004f && isUsableBitmap(mCurrentArt) && getVisibility() == VISIBLE) {
            invalidate();
        }
    }

    public void setTopScrimHeight(float topScrimPx) {
        float safe = Math.max(24f * mDensity, topScrimPx);
        if (Math.abs(mTopScrimY - safe) < 0.5f) return;
        mTopScrimY = safe;
        mMasksDirty = true;
        if (effectiveAlpha() > 0.004f && isUsableBitmap(mCurrentArt) && getVisibility() == VISIBLE) {
            invalidate();
        }
    }

    public void setScrollAlpha(float alpha) {
        float clamped = clamp01(alpha);
        if (Math.abs(mScrollAlpha - clamped) < 0.002f) return;
        mScrollAlpha = clamped;
        if (isUsableBitmap(mCurrentArt) && getVisibility() == VISIBLE) {
            invalidate();
        }
    }

    public void setChipAlpha(float alpha) {
        float clamped = clamp01(alpha);
        if (Math.abs(mChipAlpha - clamped) < 0.002f) return;
        mChipAlpha = clamped;
        if (isUsableBitmap(mCurrentArt) && getVisibility() == VISIBLE) {
            invalidate();
        }
    }

    public void cancelFadeAnimation() {
        if (mFadeAnim != null) {
            mFadeAnim.cancel();
            mFadeAnim = null;
        }
    }

    public void fadeOutAndHide(long durationMs, @Nullable Runnable onComplete) {
        cancelFadeAnimation();
        if (getVisibility() != VISIBLE || mChipAlpha <= 0.004f || !isUsableBitmap(mCurrentArt)) {
            setChipAlpha(0f);
            setVisibility(GONE);
            if (onComplete != null) onComplete.run();
            return;
        }
        float start = mChipAlpha;
        mFadeAnim = ValueAnimator.ofFloat(start, 0f);
        mFadeAnim.setDuration(durationMs);
        mFadeAnim.setInterpolator(EASE);
        mFadeAnim.addUpdateListener(anim -> setChipAlpha((float) anim.getAnimatedValue()));
        mFadeAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCanceled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCanceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                mFadeAnim = null;
                if (!mCanceled) {
                    setVisibility(GONE);
                    if (onComplete != null) onComplete.run();
                }
            }
        });
        mFadeAnim.start();
    }

    public void setAmbientUpdate(@Nullable Bitmap currentReflection,
                                 @Nullable Bitmap neighborReflection,
                                 float blend,
                                 float shiftPx,
                                 boolean animateTransition) {
        Bitmap validCur = isUsableBitmap(currentReflection) ? currentReflection : null;
        Bitmap validNbr = isUsableBitmap(neighborReflection) ? neighborReflection : null;
        float b = clamp01(blend);

        if (validCur == null) {
            if (validNbr != null) {
                validCur = validNbr;
                validNbr = null;
                b = 0f;
            } else {
                // Artworks still downloading or shelf reset: clear only if never initialized
                if (mCurrentArt == null) {
                    mDragShiftPx = shiftPx;
                    mSwipeBlend = 0f;
                }
                return;
            }
        }

        if (animateTransition) {
            startArtCrossfade(validCur, validNbr, b, shiftPx);
        } else {
            cancelCrossAnim();
            boolean changed = mCurrentArt != validCur
                    || mNeighborArt != validNbr
                    || mFadeInAlpha < 0.999f
                    || Math.abs(mSwipeBlend - b) > 0.002f
                    || Math.abs(mDragShiftPx - shiftPx) > 0.25f;

            setCurrentArt(validCur);
            setNeighborArt(validNbr);
            setPrevArt(null);
            mCrossMix = 1f;
            mFadeInAlpha = 1f;
            mSwipeBlend = validNbr != null ? b : 0f;
            mDragShiftPx = shiftPx;

            if (changed && effectiveAlpha() > 0.004f && getVisibility() == VISIBLE) {
                invalidate();
            }
        }
    }

    private void startArtCrossfade(@NonNull Bitmap nextCur,
                                   @Nullable Bitmap nextNbr,
                                   float nextBlend,
                                   float shiftPx) {
        boolean firstReveal = !isUsableBitmap(mCurrentArt) || mFadeInAlpha <= 0.004f;
        if (!firstReveal
                && mCurrentArt == nextCur
                && mNeighborArt == nextNbr
                && mCrossMix >= 0.999f
                && Math.abs(mSwipeBlend - nextBlend) <= 0.002f
                && Math.abs(mDragShiftPx - shiftPx) <= 0.25f) {
            return;
        }
        cancelCrossAnim();

        if (firstReveal) {
            setPrevArt(null);
            mCrossMix = 1f;
            mFadeInAlpha = 0f;
        } else {
            setPrevArt(mCurrentArt);
            mCrossMix = 0f;
            mFadeInAlpha = 1f;
        }

        setCurrentArt(nextCur);
        setNeighborArt(nextNbr);
        mSwipeBlend = nextNbr != null ? nextBlend : 0f;
        mDragShiftPx = shiftPx;

        float startAlpha = firstReveal ? 0f : 1f;
        mCrossAnim = ValueAnimator.ofFloat(0f, 1f);
        mCrossAnim.setDuration(CROSSFADE_MS);
        mCrossAnim.setInterpolator(EASE);
        mCrossAnim.addUpdateListener(anim -> {
            float t = (float) anim.getAnimatedValue();
            if (firstReveal) {
                mFadeInAlpha = startAlpha + (1f - startAlpha) * t;
                mCrossMix = 1f;
            } else {
                mFadeInAlpha = 1f;
                mCrossMix = t;
            }
            if (getVisibility() == VISIBLE) {
                invalidate();
            }
        });
        mCrossAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                mCrossAnim = null;
                mCrossMix = 1f;
                mFadeInAlpha = 1f;
                setPrevArt(null);
            }
        });
        mCrossAnim.start();
    }

    private void cancelCrossAnim() {
        if (mCrossAnim != null) {
            mCrossAnim.cancel();
            mCrossAnim = null;
        }
    }

    private void setCurrentArt(@Nullable Bitmap bmp) {
        if (mCurrentArt == bmp) return;
        mCurrentArt = bmp;
        mCurrentShader = buildBitmapShader(bmp);
    }

    private void setNeighborArt(@Nullable Bitmap bmp) {
        if (mNeighborArt == bmp) return;
        mNeighborArt = bmp;
        mNeighborShader = buildBitmapShader(bmp);
    }

    private void setPrevArt(@Nullable Bitmap bmp) {
        if (mPrevArt == bmp) return;
        mPrevArt = bmp;
        mPrevShader = buildBitmapShader(bmp);
    }

    @Nullable
    private static BitmapShader buildBitmapShader(@Nullable Bitmap bmp) {
        if (!isUsableBitmap(bmp)) return null;
        BitmapShader shader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        }
        return shader;
    }

    private static boolean isUsableBitmap(@Nullable Bitmap bmp) {
        return bmp != null && !bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0;
    }

    private float effectiveAlpha() {
        return mFadeInAlpha * mScrollAlpha * mChipAlpha;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        mMasksDirty = true;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelCrossAnim();
        cancelFadeAnimation();
        setCurrentArt(null);
        setNeighborArt(null);
        setPrevArt(null);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float alpha = effectiveAlpha();
        if (alpha <= 0.004f || !isUsableBitmap(mCurrentArt)) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !mShaderFailed
                && mShader != null && mCurrentShader != null) {
            drawAgsl(canvas, w, h, alpha);
        } else {
            drawFallback(canvas, w, h, alpha);
        }
    }

    private void drawAgsl(Canvas canvas, int w, int h, float alpha) {
        if (mShader == null || mCurrentArt == null || mCurrentShader == null) return;

        float halfCard = mCardHeight * 0.5f;
        float spillPx = 45f * mDensity;
        float captionY = mCardCenterY + halfCard + 26f * mDensity;
        float slotStepPx = mCardHeight + 16.5f * mDensity;
        float fadeEndY = Math.min(h, mFadeEndY);

        Bitmap nbrBmp = isUsableBitmap(mNeighborArt) && mNeighborShader != null ? mNeighborArt : mCurrentArt;
        BitmapShader nbrShader = mNeighborShader != null ? mNeighborShader : mCurrentShader;
        Bitmap prevBmp = isUsableBitmap(mPrevArt) && mPrevShader != null ? mPrevArt : mCurrentArt;
        BitmapShader prevShader = mPrevShader != null ? mPrevShader : mCurrentShader;

        mShader.setInputShader("uCurrentArt", mCurrentShader);
        mShader.setInputShader("uNeighborArt", nbrShader);
        mShader.setInputShader("uPrevArt", prevShader);

        mShader.setFloatUniform("uResolution", (float) w, (float) h);
        mShader.setFloatUniform("uCurrentSize", (float) mCurrentArt.getWidth(), (float) mCurrentArt.getHeight());
        mShader.setFloatUniform("uNeighborSize", (float) nbrBmp.getWidth(), (float) nbrBmp.getHeight());
        mShader.setFloatUniform("uPrevSize", (float) prevBmp.getWidth(), (float) prevBmp.getHeight());

        mShader.setFloatUniform("uSwipeBlend", mSwipeBlend);
        mShader.setFloatUniform("uCrossMix", mCrossMix);
        mShader.setFloatUniform("uDragShift", mDragShiftPx);
        mShader.setFloatUniform("uSlotStep", slotStepPx);
        mShader.setFloatUniform("uCardCenterY", mCardCenterY);
        mShader.setFloatUniform("uCardHalfW", halfCard);
        mShader.setFloatUniform("uCardHalfH", halfCard);
        mShader.setFloatUniform("uSpillPx", spillPx);
        mShader.setFloatUniform("uCaptionY", captionY);
        mShader.setFloatUniform("uTopScrimY", mTopScrimY);
        mShader.setFloatUniform("uFadeEndY", fadeEndY);
        mShader.setFloatUniform("uAlpha", alpha);

        mShaderPaint.setShader(mShader);
        canvas.drawRect(0f, 0f, w, Math.min(h, fadeEndY + 2f), mShaderPaint);
    }

    private void drawFallback(Canvas canvas, int w, int h, float alpha) {
        float drawBottom = Math.min(h, mFadeEndY);
        if (drawBottom <= 1f || !isUsableBitmap(mCurrentArt)) return;
        if (mMasksDirty || Math.abs(mLastMaskBottom - drawBottom) > 0.5f) {
            rebuildFallbackMasks(drawBottom);
        }

        int save = canvas.save();
        canvas.clipRect(0f, 0f, w, drawBottom);

        float centerX = w * 0.5f;
        float centerY = mCardCenterY * 0.64f;
        float span = Math.max(w, drawBottom * 0.92f) * ZOOM_SCALE;
        float slotStepPx = mCardHeight + 16.5f * mDensity;

        if (mCrossMix < 0.999f && isUsableBitmap(mPrevArt)) {
            drawScaledReflection(canvas, mPrevArt, centerX, centerY, span, 0f,
                    alpha * (1f - mCrossMix));
        }
        float curWeight = mCrossMix * (1f - mSwipeBlend);
        drawScaledReflection(canvas, mCurrentArt, centerX, centerY, span,
                mDragShiftPx * PARALLAX_FACTOR, alpha * curWeight);

        if (mSwipeBlend > 0.002f && isUsableBitmap(mNeighborArt)) {
            float nbrSignedStep = mDragShiftPx > 0f ? -slotStepPx : slotStepPx;
            float nbrShift = (mDragShiftPx + nbrSignedStep) * PARALLAX_FACTOR;
            drawScaledReflection(canvas, mNeighborArt, centerX, centerY, span,
                    nbrShift, alpha * mCrossMix * mSwipeBlend);
        }

        int maskAlpha = Math.max(0, Math.min(255, Math.round(alpha * 255f)));
        if (mScrimShader != null) {
            mMaskPaint.setShader(mScrimShader);
            mMaskPaint.setAlpha(maskAlpha);
            canvas.drawRect(0f, 0f, w, mTopScrimY, mMaskPaint);
        }
        if (mBottomMaskShader != null) {
            mMaskPaint.setShader(mBottomMaskShader);
            mMaskPaint.setAlpha(255);
            canvas.drawRect(0f, mCardCenterY * 0.62f, w, drawBottom, mMaskPaint);
        }

        canvas.restoreToCount(save);
    }

    private void drawScaledReflection(Canvas canvas, Bitmap bmp, float cx, float cy,
                                      float span, float shiftX, float weight) {
        if (weight <= 0.004f) return;
        int byteAlpha = Math.max(0, Math.min(255, Math.round(clamp01(weight) * 255f)));
        mSrcRect.set(0, 0, bmp.getWidth(), bmp.getHeight());
        float half = span * 0.5f;
        mDstRect.set(cx + shiftX - half, cy - half, cx + shiftX + half, cy + half);
        mFallbackPaint.setAlpha(byteAlpha);
        canvas.drawBitmap(bmp, mSrcRect, mDstRect, mFallbackPaint);
    }

    private void rebuildFallbackMasks(float drawBottom) {
        mMasksDirty = false;
        mLastMaskBottom = drawBottom;

        int bgTrans = mBgColor & 0x00FFFFFF;
        int bgOpaque = mBgColor | 0xFF000000;
        mScrimShader = new LinearGradient(0f, 0f, 0f, Math.max(1f, mTopScrimY),
                new int[] {withAlpha(mBgColor, 0.22f), bgTrans},
                new float[] {0f, 1f}, Shader.TileMode.CLAMP);

        float tailStart = Math.max(mCardCenterY * 0.62f, drawBottom * 0.45f);
        mBottomMaskShader = new LinearGradient(0f, tailStart, 0f, drawBottom,
                new int[] {bgTrans, withAlpha(mBgColor, 0.58f), bgOpaque},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    private static int withAlpha(int color, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(clamp01(alpha) * 255f)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
