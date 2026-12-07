package com.newtube.mobile.ui.playback;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Scoped React Bits <SpotlightCard/> (shape="beam", theme="dark") overlay for the MeeTune
 * bottom Liquid Glass control card (@id/meetune_player_controls). Draws surface beam illumination
 * behind children and a 1dp specular borderGlow along the 28dp perimeter, without altering GlassView.
 */
public final class PlayerSpotlightFrame extends FrameLayout {
    // Locked configuration
    private static final int SPOTLIGHT_COLOR_RGB = 0x00FFFFFF;
    private static final float INTENSITY = 0.1f;
    private static final float BORDER_GLOW = 0.1f;
    private static final float SPOTLIGHT_SIZE_DP = 300f;
    private static final float SOFTNESS = 1.0f;
    private static final float PROXIMITY_DP = 240f;
    private static final float SMOOTHING = 0.3f;
    private static final float CORNER_DP = 28f;
    private static final int STOPS = 15;

    private final float mDensity;
    private final float mSpotlightSizePx;
    private final float mProximityPx;
    private float mCornerPx;
    private float mEdgeCornerPx;

    private final RadialGradient mLightShader;
    private final RadialGradient mEdgeShader;
    private final Matrix mLightMatrix = new Matrix();
    private final Matrix mEdgeMatrix = new Matrix();
    private final Paint mLightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path mClipPath = new Path();
    private final RectF mSurfaceRect = new RectF();
    private final RectF mEdgeRect = new RectF();
    private final int[] mScreenLoc = new int[2];

    private float mStateX;
    private float mStateY;
    private float mTargetX;
    private float mTargetY;
    private float mPresence;
    private float mFlare;
    private boolean mPointerActive;
    private boolean mPressed;
    private boolean mWasDrawn;
    private boolean mTickScheduled;
    private long mLastTickMs;
    private boolean mBorderGlowEnabled = true;

    public PlayerSpotlightFrame(@NonNull Context context) {
        this(context, null);
    }

    public PlayerSpotlightFrame(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PlayerSpotlightFrame(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(false);
        mDensity = context.getResources().getDisplayMetrics().density;
        mSpotlightSizePx = SPOTLIGHT_SIZE_DP * mDensity;
        mProximityPx = PROXIMITY_DP * mDensity;
        mCornerPx = CORNER_DP * mDensity;
        float halfStroke = 0.5f * mDensity;
        mEdgeCornerPx = Math.max(0f, mCornerPx - halfStroke);

        int[] surfaceColors = new int[STOPS];
        float[] surfacePos = new float[STOPS];
        buildFalloff(SOFTNESS, surfaceColors, surfacePos);
        mLightShader = new RadialGradient(0f, 0f, 1f, surfaceColors, surfacePos, Shader.TileMode.CLAMP);

        int[] edgeColors = new int[STOPS];
        float[] edgePos = new float[STOPS];
        buildFalloff(SOFTNESS, edgeColors, edgePos);
        mEdgeShader = new RadialGradient(0f, 0f, 1f, edgeColors, edgePos, Shader.TileMode.CLAMP);

        mLightPaint.setShader(mLightShader);
        mLightPaint.setStyle(Paint.Style.FILL);

        mEdgePaint.setShader(mEdgeShader);
        mEdgePaint.setStyle(Paint.Style.STROKE);
        mEdgePaint.setStrokeWidth(1f * mDensity);
    }

    private static void buildFalloff(float softness, int[] outColors, float[] outPositions) {
        float soft = Math.max(0f, Math.min(1f, softness));
        float core = (float) Math.pow(1f - soft, 1.5) * 0.85f;
        float span = Math.max(1e-5f, 1f - core);
        for (int i = 0; i < STOPS; i++) {
            float t = core + ((1f - core) * i) / (STOPS - 1f);
            float g = (t - core) / span;
            float smooth = 1f - g * g * (3f - 2f * g);
            float glow = (float) (Math.exp(-4.6 * g * g) * (1.0 - Math.pow(g, 6)));
            float alpha = Math.max(0f, Math.min(1f, smooth + (glow - smooth) * soft));
            outColors[i] = (Math.round(alpha * 255f) << 24) | SPOTLIGHT_COLOR_RGB;
            outPositions[i] = t;
        }
    }

    /** Non-consuming observation for touches inside the card; children still handle all clicks/scrubbing. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        onScreenPointer(ev.getRawX(), ev.getRawY(), ev.getActionMasked(), true);
        return super.dispatchTouchEvent(ev);
    }

    /** Updates spotlight pointer target in screen coordinates without consuming touch events. */
    public void onScreenPointer(float rawX, float rawY, int action, boolean fromCard) {
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mPointerActive = false;
            mPressed = false;
            scheduleTick();
            return;
        }
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE) {
            return;
        }
        getLocationOnScreen(mScreenLoc);
        float tx = rawX - mScreenLoc[0];
        float ty = rawY - mScreenLoc[1];
        mPointerActive = true;
        mTargetX = tx;
        mTargetY = ty;
        mPressed = fromCard && tx >= 0f && tx <= getWidth() && ty >= 0f && ty <= getHeight();

        float target = computeTargetPresence(tx, ty);
        if (mPresence < 0.02f && target > 0f) {
            mStateX = tx;
            mStateY = ty;
        }
        scheduleTick();
    }

    public void setBorderGlowEnabled(boolean enabled) {
        if (mBorderGlowEnabled != enabled) {
            mBorderGlowEnabled = enabled;
            invalidate();
        }
    }

    public void setCornerRadiusDp(float dp) {
        mCornerPx = Math.max(0f, dp * mDensity);
        float halfStroke = 0.5f * mDensity;
        mEdgeCornerPx = Math.max(0f, mCornerPx - halfStroke);
        int w = getWidth();
        int h = getHeight();
        if (w > 0 && h > 0) {
            mClipPath.reset();
            mClipPath.addRoundRect(mSurfaceRect, mCornerPx, mCornerPx, Path.Direction.CW);
        }
        invalidate();
    }

    /** Resets presence, flare, and pointer state cleanly (e.g. player hidden or detached). */
    public void reset() {
        mPointerActive = false;
        mPressed = false;
        mPresence = 0f;
        mFlare = 0f;
        mTickScheduled = false;
        mLastTickMs = 0L;
        removeCallbacks(mTickRunnable);
        if (mWasDrawn) {
            mWasDrawn = false;
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        mSurfaceRect.set(0f, 0f, w, h);
        float inset = 0.5f * mDensity;
        mEdgeRect.set(inset, inset, Math.max(inset, w - inset), Math.max(inset, h - inset));
        mClipPath.reset();
        mClipPath.addRoundRect(mSurfaceRect, mCornerPx, mCornerPx, Path.Direction.CW);
    }

    @Override
    protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mPresence <= 0.001f || getWidth() <= 0 || getHeight() <= 0) {
            mWasDrawn = false;
            return;
        }
        mWasDrawn = true;
        float size = mSpotlightSizePx * (1f + 0.2f * mFlare);
        float boost = 1f + 0.7f * mFlare;
        float rx = size * 0.55f;
        float ry = Math.max(size * 0.6f, mStateY + size * 0.55f);

        mLightMatrix.reset();
        mLightMatrix.setScale(rx, ry);
        mLightMatrix.postTranslate(mStateX, 0f);
        mLightShader.setLocalMatrix(mLightMatrix);

        float lightAlpha = Math.min(1f, mPresence * INTENSITY * boost);
        mLightPaint.setAlpha(Math.round(lightAlpha * 255f));

        int save = canvas.save();
        canvas.clipPath(mClipPath);
        canvas.drawRoundRect(mSurfaceRect, mCornerPx, mCornerPx, mLightPaint);
        canvas.restoreToCount(save);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (!mBorderGlowEnabled || mPresence <= 0.001f || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        float size = mSpotlightSizePx * (1f + 0.2f * mFlare);
        float boost = 1f + 0.7f * mFlare;
        float rimSize = size * 0.6f;
        float rxRim = rimSize * 0.55f;
        float ryRim = Math.max(rimSize * 0.6f, rimSize * 0.55f);

        mEdgeMatrix.reset();
        mEdgeMatrix.setScale(rxRim, ryRim);
        mEdgeMatrix.postTranslate(mStateX, 0f);
        mEdgeShader.setLocalMatrix(mEdgeMatrix);

        float edgeAlpha = Math.min(1f, mPresence * BORDER_GLOW * boost);
        mEdgePaint.setAlpha(Math.round(edgeAlpha * 255f));
        canvas.drawRoundRect(mEdgeRect, mEdgeCornerPx, mEdgeCornerPx, mEdgePaint);
    }

    private float computeTargetPresence(float tx, float ty) {
        if (!mPointerActive) return 0f;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return 0f;
        float gx = Math.max(0f, Math.max(-tx, tx - w));
        float gy = Math.max(0f, Math.max(-ty, ty - h));
        double gap = Math.hypot(gx, gy);
        if (gap == 0.0) return 1f;
        if (gap < mProximityPx) {
            float k = (float) (1.0 - gap / mProximityPx);
            return k * k;
        }
        return 0f;
    }

    private boolean isReducedMotion() {
        return Settings.Global.getFloat(getContext().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    private void scheduleTick() {
        if (!mTickScheduled && isAttachedToWindow()) {
            mTickScheduled = true;
            mLastTickMs = 0L;
            postInvalidateOnAnimation();
            postOnAnimation(mTickRunnable);
        }
    }

    private final Runnable mTickRunnable = new Runnable() {
        @Override
        public void run() {
            mTickScheduled = false;
            if (!isAttachedToWindow()) return;

            long now = SystemClock.uptimeMillis();
            float dt = mLastTickMs == 0L ? (1f / 60f)
                    : Math.max(0.001f, Math.min(0.05f, (now - mLastTickMs) / 1000f));
            mLastTickMs = now;

            boolean reduce = isReducedMotion();
            float target = computeTargetPresence(mTargetX, mTargetY);
            float press = (mPressed && !reduce) ? 1f : 0f;

            float follow = reduce ? 1f : (float) (1.0 - Math.exp(-dt / (0.015 + SMOOTHING * 0.22)));
            mStateX += (mTargetX - mStateX) * follow;
            mStateY += (mTargetY - mStateY) * follow;

            float fade = reduce ? 1f : (float) (1.0 - Math.exp(-dt / (target > mPresence ? 0.10 : 0.32)));
            mPresence += (target - mPresence) * fade;
            if (Math.abs(target - mPresence) < 0.002f || reduce) {
                mPresence = target;
            }

            float flareFade = reduce ? 1f : (float) (1.0 - Math.exp(-dt / (press > 0f ? 0.05 : 0.28)));
            mFlare += (press - mFlare) * flareFade;
            if (Math.abs(press - mFlare) < 0.002f || reduce) {
                mFlare = press;
            }

            boolean settled = Math.abs(mTargetX - mStateX) <= 0.1f
                    && Math.abs(mTargetY - mStateY) <= 0.1f
                    && mPresence == target
                    && mFlare == press;

            if (mPresence > 0.001f || mWasDrawn || target > 0f) {
                invalidate();
            }

            if (settled) {
                mStateX = mTargetX;
                mStateY = mTargetY;
                mLastTickMs = 0L;
            } else {
                mTickScheduled = true;
                postOnAnimation(this);
            }
        }
    };
}
