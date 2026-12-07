package com.newtube.mobile.ui.playback

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.provider.Settings
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.newtube.mobile.ui.common.BatterySaver
import kotlinx.coroutines.isActive
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val CROSSFADE_MS = 500L
private const val SWIPE_SETTLE_MS = 220L
private const val REFLECTION_SIZE_PX = 64
private const val BLUR_RADIUS = 3
private const val BLUR_PASSES = 3

private const val LOCKED_BLUR_DIFFUSION = 1.00f
private const val LOCKED_VIBRANCE_SATURATION = 2.00f
private const val LOCKED_EXPOSURE_BRIGHTNESS = 0.85f
private const val LOCKED_CONTRAST_DARK_DEPTH = 1.35f
private const val LOCKED_LIQUID_SPEED = 2.00f

private val EASE: Interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

private const val LIQUID_REFLECTION_AGSL = """
uniform shader uCurrentArt;
uniform shader uNeighborArt;
uniform shader uPrevArt;
uniform float2 uResolution;
uniform float2 uCurrentSize;
uniform float2 uNeighborSize;
uniform float2 uPrevSize;
uniform float uSwipeBlend;
uniform float uCrossMix;
uniform float uTime;
uniform float uAlpha;
uniform float uBlurSpread;
uniform float uVibrance;
uniform float uExposure;
uniform float uContrast;

float3 igNoiseDither(float2 p) {
    float n1 = fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715))));
    float n2 = fract(52.9829189 * fract(dot(p + float2(1.0, 1.0), float2(0.06711056, 0.00583715))));
    return float3((n1 - n2) * (1.5 / 255.0));
}

float3 sampleArtTap(shader tex, float2 texSize, float2 uv) {
    float2 cUv = clamp(uv, float2(0.015), float2(0.985));
    return float3(tex.eval(cUv * max(texSize, float2(1.0))).rgb);
}

float3 sampleLiquid(shader tex, float2 texSize, float2 baseUv, float2 extraWave, float spread) {
    float2 center = baseUv + extraWave;
    if (spread <= 0.01) {
        return sampleArtTap(tex, texSize, center);
    }
    float r = spread * 0.070;
    float3 acc = sampleArtTap(tex, texSize, center) * 0.28;
    acc += sampleArtTap(tex, texSize, center + float2( r,  0.0)) * 0.12;
    acc += sampleArtTap(tex, texSize, center + float2(-r,  0.0)) * 0.12;
    acc += sampleArtTap(tex, texSize, center + float2( 0.0,  r)) * 0.12;
    acc += sampleArtTap(tex, texSize, center + float2( 0.0, -r)) * 0.12;
    float d = r * 0.7071;
    acc += sampleArtTap(tex, texSize, center + float2( d,  d)) * 0.06;
    acc += sampleArtTap(tex, texSize, center + float2(-d,  d)) * 0.06;
    acc += sampleArtTap(tex, texSize, center + float2( d, -d)) * 0.06;
    acc += sampleArtTap(tex, texSize, center + float2(-d, -d)) * 0.06;
    return acc;
}

half4 main(float2 fragCoord) {
    if (uAlpha <= 0.004) {
        return half4(0.0);
    }
    float2 res = max(uResolution, float2(1.0));
    float2 uv = fragCoord / res;
    float aspect = res.x / res.y;

    float t = uTime * 0.43;
    float2 scaledUv = (uv - float2(0.5, 0.46)) * float2(aspect, 1.0) / 1.18 + float2(0.5);
    float2 wave = float2(
        0.042 * sin(uv.y * 3.2 + t) + 0.022 * cos(uv.x * 2.5 - t * 0.8),
        0.042 * cos(uv.x * 2.9 - t * 0.9) + 0.022 * sin(uv.y * 2.6 + t * 0.7)
    );

    float spread = clamp(uBlurSpread, 0.0, 1.0);
    float3 curRgb = sampleLiquid(uCurrentArt, uCurrentSize, scaledUv, wave, spread);
    float3 rgb = curRgb;
    if (uSwipeBlend > 0.001) {
        float2 nbrWave = wave * float2(-1.0, 1.0);
        float3 nbrRgb = sampleLiquid(uNeighborArt, uNeighborSize, scaledUv, nbrWave, spread);
        rgb = mix(curRgb, nbrRgb, clamp(uSwipeBlend, 0.0, 1.0));
    }
    if (uCrossMix < 0.999) {
        float3 prevRgb = sampleLiquid(uPrevArt, uPrevSize, scaledUv, wave, spread);
        rgb = mix(prevRgb, rgb, clamp(uCrossMix, 0.0, 1.0));
    }

    // Locked Vibrance (2.00) + OLED Dark Depth Contrast (1.35) + Exposure (0.85), safely clamped [0, 1]
    float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    rgb = clamp(mix(float3(luma), rgb, uVibrance), 0.0, 1.0);
    float postLuma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    float highlight = smoothstep(0.05, 0.72, postLuma);
    float contrastCurve = max(0.35, uContrast * 1.10);
    float depthGain = mix(0.60, 1.28, highlight) * (uExposure / 0.56);
    float3 shaped = pow(max(rgb, float3(0.001)), float3(contrastCurve)) * clamp(depthGain * 0.56, 0.12, 1.28);

    // Subtle edge & top status-bar vignette so white icons & Liquid Glass pop without muting highlights
    float radVig = 1.0 - 0.16 * smoothstep(0.35, 1.15, length((uv - float2(0.5, 0.45)) * float2(1.0, 1.05)));
    float topVig = 1.0 - 0.22 * (1.0 - smoothstep(0.0, 0.16, uv.y));
    float3 outRgb = clamp(shaped * radVig * topVig, 0.0, 1.0) * uAlpha;
    outRgb = clamp(outRgb + igNoiseDither(fragCoord), 0.0, 1.0);
    return half4(half3(outRgb), half(uAlpha));
}
"""

internal class ReflectionEntry(
    val bitmap: Bitmap,
    val shader: BitmapShader
)

/**
 * Shared state holding pre-blurred artwork shaders, crossfade/swipe progress, playback motion state,
 * and locked ambient shader parameters for the isolated Compose backdrop.
 */
@Stable
class MusicPlayerAmbientState {
    private val reflectionCache = WeakHashMap<Bitmap, ReflectionEntry>()

    internal var currentEntry by mutableStateOf<ReflectionEntry?>(null)
    internal var neighborEntry by mutableStateOf<ReflectionEntry?>(null)
    internal var prevEntry by mutableStateOf<ReflectionEntry?>(null)

    internal var swipeBlend by mutableFloatStateOf(0f)
    internal var crossMix by mutableFloatStateOf(1f)
    internal var fadeInAlpha by mutableFloatStateOf(0f)
    internal var phaseTime by mutableFloatStateOf(0f)

    internal var motionActive by mutableStateOf(false)
    internal var visible by mutableStateOf(false)

    val blurDiffusion: Float = LOCKED_BLUR_DIFFUSION
    val vibranceSaturation: Float = LOCKED_VIBRANCE_SATURATION
    val exposureBrightness: Float = LOCKED_EXPOSURE_BRIGHTNESS
    val contrastDarkDepth: Float = LOCKED_CONTRAST_DARK_DEPTH
    val liquidSpeed: Float = LOCKED_LIQUID_SPEED

    private var crossAnim: ValueAnimator? = null
    private var swipeReturnAnim: ValueAnimator? = null

    fun setVisible(isVisible: Boolean) {
        visible = isVisible
    }

    fun setMotionActive(active: Boolean) {
        motionActive = active
    }

    fun setCoverBitmap(bmp: Bitmap?, animate: Boolean) {
        val target = resolveReflection(bmp) ?: return
        cancelSwipeReturnAnim()
        neighborEntry = null
        swipeBlend = 0f

        if (!animate || currentEntry == null || fadeInAlpha <= 0.004f) {
            cancelCrossAnim()
            prevEntry = null
            currentEntry = target
            crossMix = 1f
            if (fadeInAlpha <= 0.004f && animate) {
                startFadeInReveal(target)
            } else {
                fadeInAlpha = 1f
            }
            return
        }

        if (currentEntry === target && crossMix >= 0.999f) {
            return
        }

        cancelCrossAnim()
        prevEntry = currentEntry
        currentEntry = target
        crossMix = 0f
        fadeInAlpha = 1f

        val anim = ValueAnimator.ofFloat(0f, 1f)
        crossAnim = anim
        anim.duration = CROSSFADE_MS
        anim.interpolator = EASE
        anim.addUpdateListener { a ->
            crossMix = a.animatedValue as Float
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (crossAnim === anim) crossAnim = null
                crossMix = 1f
                prevEntry = null
            }
        })
        anim.start()
    }

    private fun startFadeInReveal(target: ReflectionEntry) {
        cancelCrossAnim()
        currentEntry = target
        prevEntry = null
        crossMix = 1f
        fadeInAlpha = 0f

        val anim = ValueAnimator.ofFloat(0f, 1f)
        crossAnim = anim
        anim.duration = CROSSFADE_MS
        anim.interpolator = EASE
        anim.addUpdateListener { a ->
            fadeInAlpha = a.animatedValue as Float
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (crossAnim === anim) crossAnim = null
                fadeInAlpha = 1f
            }
        })
        anim.start()
    }

    fun setSwipeBlend(incomingBmp: Bitmap?, progress: Float) {
        cancelSwipeReturnAnim()
        val p = progress.coerceIn(0f, 1f)
        val next = resolveReflection(incomingBmp) ?: return
        if (neighborEntry === next && abs(swipeBlend - p) < 0.004f) {
            return
        }
        neighborEntry = next
        swipeBlend = p
    }

    fun clearSwipeBlend(animate: Boolean) {
        if (neighborEntry == null || swipeBlend <= 0.002f) {
            neighborEntry = null
            swipeBlend = 0f
            return
        }
        if (!animate) {
            cancelSwipeReturnAnim()
            neighborEntry = null
            swipeBlend = 0f
            return
        }
        cancelSwipeReturnAnim()
        val start = swipeBlend
        val anim = ValueAnimator.ofFloat(start, 0f)
        swipeReturnAnim = anim
        anim.duration = SWIPE_SETTLE_MS
        anim.interpolator = EASE
        anim.addUpdateListener { a ->
            swipeBlend = a.animatedValue as Float
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (swipeReturnAnim === anim) swipeReturnAnim = null
                neighborEntry = null
                swipeBlend = 0f
            }
        })
        anim.start()
    }

    fun release() {
        cancelCrossAnim()
        cancelSwipeReturnAnim()
        motionActive = false
        visible = false
        currentEntry = null
        neighborEntry = null
        prevEntry = null
    }

    private fun cancelCrossAnim() {
        crossAnim?.cancel()
        crossAnim = null
    }

    private fun cancelSwipeReturnAnim() {
        swipeReturnAnim?.cancel()
        swipeReturnAnim = null
    }

    private fun resolveReflection(src: Bitmap?): ReflectionEntry? {
        if (!isUsableBitmap(src) || src == null) return null
        val cached = reflectionCache[src]
        if (cached != null && isUsableBitmap(cached.bitmap)) {
            return cached
        }
        val blurred = createBlurredReflection(src) ?: return null
        val shader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }
        return ReflectionEntry(blurred, shader).also {
            reflectionCache[src] = it
        }
    }
}

@Composable
fun MusicPlayerAmbientLayer(state: MusicPlayerAmbientState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val shaderPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val fallbackPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            val sat = ColorMatrix().apply { setSaturation(LOCKED_VIBRANCE_SATURATION) }
            val scale = LOCKED_CONTRAST_DARK_DEPTH * LOCKED_EXPOSURE_BRIGHTNESS
            val shift = 127.5f * (1f - LOCKED_CONTRAST_DARK_DEPTH) * LOCKED_EXPOSURE_BRIGHTNESS
            val tone = ColorMatrix(
                floatArrayOf(
                    scale, 0f, 0f, 0f, shift,
                    0f, scale, 0f, 0f, shift,
                    0f, 0f, scale, 0f, shift,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            sat.postConcat(tone)
            colorFilter = ColorMatrixColorFilter(sat)
        }
    }
    val vignettePaint = remember { Paint() }
    val srcRect = remember { Rect() }
    val dstRect = remember { RectF() }

    val shaderHolder = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                RuntimeShader(LIQUID_REFLECTION_AGSL)
            } catch (_: RuntimeException) {
                null
            }
        } else {
            null
        }
    }

    var cachedVignette by remember { mutableStateOf<Shader?>(null) }
    var lastVignetteH by remember { mutableStateOf(0) }

    // Zero idle GPU cost: advance locked 2.00f liquid motion only when visible, playing, and !BatterySaver.lite()
    LaunchedEffect(state.motionActive, state.visible) {
        if (!state.motionActive || !state.visible) return@LaunchedEffect
        var lastNs = 0L
        while (isActive) {
            if (BatterySaver.lite() || isReducedMotion(context)) {
                lastNs = 0L
                kotlinx.coroutines.delay(250L)
                continue
            }
            withFrameNanos { nowNs ->
                if (lastNs != 0L) {
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    state.phaseTime += dt * LOCKED_LIQUID_SPEED
                }
                lastNs = nowNs
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val current = state.currentEntry ?: return@Canvas
        val alpha = state.fadeInAlpha
        if (alpha <= 0.004f) return@Canvas
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val canvas = drawContext.canvas.nativeCanvas
        val neighbor = state.neighborEntry
        val prev = state.prevEntry
        val swipe = state.swipeBlend
        val cross = state.crossMix
        val phase = state.phaseTime

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shaderHolder != null) {
            val nbr = neighbor ?: current
            val prv = prev ?: current

            shaderHolder.setInputShader("uCurrentArt", current.shader)
            shaderHolder.setInputShader("uNeighborArt", nbr.shader)
            shaderHolder.setInputShader("uPrevArt", prv.shader)

            shaderHolder.setFloatUniform("uResolution", w, h)
            shaderHolder.setFloatUniform("uCurrentSize", current.bitmap.width.toFloat(), current.bitmap.height.toFloat())
            shaderHolder.setFloatUniform("uNeighborSize", nbr.bitmap.width.toFloat(), nbr.bitmap.height.toFloat())
            shaderHolder.setFloatUniform("uPrevSize", prv.bitmap.width.toFloat(), prv.bitmap.height.toFloat())

            shaderHolder.setFloatUniform("uSwipeBlend", if (neighbor != null) swipe else 0f)
            shaderHolder.setFloatUniform("uCrossMix", if (prev != null) cross else 1f)
            shaderHolder.setFloatUniform("uTime", phase)
            shaderHolder.setFloatUniform("uAlpha", alpha)
            shaderHolder.setFloatUniform("uBlurSpread", LOCKED_BLUR_DIFFUSION)
            shaderHolder.setFloatUniform("uVibrance", LOCKED_VIBRANCE_SATURATION)
            shaderHolder.setFloatUniform("uExposure", LOCKED_EXPOSURE_BRIGHTNESS)
            shaderHolder.setFloatUniform("uContrast", LOCKED_CONTRAST_DARK_DEPTH)

            shaderPaint.shader = shaderHolder
            canvas.drawRect(0f, 0f, w, h, shaderPaint)
        } else {
            canvas.drawColor(0xFF0A0A0D.toInt())
            val cx = w * 0.5f
            val cy = h * 0.46f
            val span = max(w, h) * (1.16f + LOCKED_BLUR_DIFFUSION * 0.14f)
            val t = phase * 0.43f
            val dx = sin(t) * w * 0.035f
            val dy = cos(t * 0.9f) * h * 0.035f

            if (prev != null && cross < 0.999f) {
                drawFallbackBitmap(canvas, fallbackPaint, srcRect, dstRect, prev.bitmap, cx + dx, cy + dy, span, alpha * (1f - cross))
            }
            val curWeight = (if (prev != null) cross else 1f) * (1f - (if (neighbor != null) swipe else 0f))
            drawFallbackBitmap(canvas, fallbackPaint, srcRect, dstRect, current.bitmap, cx + dx, cy + dy, span, alpha * curWeight)
            if (neighbor != null && swipe > 0.002f) {
                drawFallbackBitmap(
                    canvas,
                    fallbackPaint,
                    srcRect,
                    dstRect,
                    neighbor.bitmap,
                    cx - dx,
                    cy + dy,
                    span,
                    alpha * (if (prev != null) cross else 1f) * swipe
                )
            }

            val intH = h.roundToInt()
            if (cachedVignette == null || lastVignetteH != intH) {
                lastVignetteH = intH
                cachedVignette = LinearGradient(
                    0f, 0f, 0f, h * 0.20f,
                    intArrayOf(0x38000000, 0x00000000),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            vignettePaint.shader = cachedVignette
            canvas.drawRect(0f, 0f, w, h * 0.20f, vignettePaint)
        }
    }
}

object MusicPlayerAmbientBinder {
    @JvmStatic
    fun bindBackdrop(view: ComposeView, state: MusicPlayerAmbientState) {
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        view.setContent {
            MusicPlayerAmbientLayer(state = state)
        }
    }
}

private fun createBlurredReflection(src: Bitmap): Bitmap? {
    val sw = src.width
    val sh = src.height
    if (sw <= 0 || sh <= 0) return null

    val crop = min(sw, sh)
    val left = (sw - crop) / 2
    val top = (sh - crop) / 2
    val size = REFLECTION_SIZE_PX

    val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    val p = Paint(Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(src, Rect(left, top, left + crop, top + crop), Rect(0, 0, size, size), p)

    val px = IntArray(size * size)
    val tmp = IntArray(size * size)
    out.getPixels(px, 0, size, 0, 0, size, size)
    for (pass in 0 until BLUR_PASSES) {
        boxBlurPass(px, tmp, size, size, 1, size, BLUR_RADIUS)
        boxBlurPass(tmp, px, size, size, size, 1, BLUR_RADIUS)
    }
    out.setPixels(px, 0, size, 0, 0, size, size)
    return out
}

private fun boxBlurPass(src: IntArray, dst: IntArray, len: Int, lines: Int, step: Int, stride: Int, radius: Int) {
    for (line in 0 until lines) {
        val base = line * stride
        for (i in 0 until len) {
            var r = 0
            var g = 0
            var b = 0
            var count = 0
            val kStart = max(0, i - radius)
            val kEnd = min(len - 1, i + radius)
            for (k in kStart..kEnd) {
                val c = src[base + k * step]
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
                count++
            }
            dst[base + i * step] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
        }
    }
}

private fun drawFallbackBitmap(
    canvas: android.graphics.Canvas,
    paint: Paint,
    srcRect: Rect,
    dstRect: RectF,
    bmp: Bitmap,
    cx: Float,
    cy: Float,
    span: Float,
    weight: Float
) {
    if (weight <= 0.004f || !isUsableBitmap(bmp)) return
    val alpha = (weight.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    srcRect.set(0, 0, bmp.width, bmp.height)
    val half = span * 0.5f
    dstRect.set(cx - half, cy - half, cx + half, cy + half)
    paint.alpha = alpha
    canvas.drawBitmap(bmp, srcRect, dstRect, paint)
}

private fun isUsableBitmap(bmp: Bitmap?): Boolean {
    return bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0
}

private fun isReducedMotion(context: Context): Boolean {
    return Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f
    ) == 0f
}
