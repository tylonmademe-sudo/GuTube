package com.newtube.mobile.ui.playback

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp

/**
 * Reactive playback state powering [MeeTuneWavySeekBar]. Updated from MeeTunePlayerSkin ticks.
 */
@Stable
class MeeTuneSeekState {
    var progress by mutableFloatStateOf(0f)
    var durationMs by mutableStateOf(0L)
    var isPlaying by mutableStateOf(false)
    var isBuffering by mutableStateOf(false)
    var isLive by mutableStateOf(false)

    fun update(positionMs: Long, durationMs: Long, playing: Boolean, buffering: Boolean, live: Boolean) {
        this.durationMs = durationMs
        this.isPlaying = playing
        this.isBuffering = buffering
        this.isLive = live
        this.progress = when {
            live -> 1f
            durationMs > 0L -> (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    fun snapProgress(fraction: Float) {
        progress = fraction.coerceIn(0f, 1f)
    }
}

/** Callbacks invoked by [MeeTuneWavySeekBar] during touch scrubbing and seek commit. */
interface MeeTuneSeekCallbacks {
    fun onScrubStart(fraction: Float)
    fun onScrubPreview(fraction: Float)
    fun onSeekTo(fraction: Float)
    fun onScrubCancel()
}

@Composable
fun MeeTuneWavySeekBar(
    state: MeeTuneSeekState,
    callbacks: MeeTuneSeekCallbacks,
    modifier: Modifier = Modifier
) {
    val hostView = LocalView.current

    var trackWidthPx by remember { mutableIntStateOf(0) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    val activeTrackColor = Color.White
    val inactiveTrackColor = Color.White.copy(alpha = 0.22f)

    val displayProgress = when {
        state.isLive -> 1f
        isScrubbing -> scrubFraction.coerceIn(0f, 1f)
        else -> state.progress.coerceIn(0f, 1f)
    }

    fun fractionForX(x: Float): Float {
        val w = trackWidthPx.coerceAtLeast(1)
        return (x / w.toFloat()).coerceIn(0f, 1f)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { trackWidthPx = it.width }
            .pointerInput(state.isLive, state.durationMs) {
                if (state.isLive || state.durationMs <= 0L) return@pointerInput
                detectTapGestures(
                    onTap = { offset ->
                        val fraction = fractionForX(offset.x)
                        hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        callbacks.onScrubStart(fraction)
                        callbacks.onSeekTo(fraction)
                    }
                )
            }
            .pointerInput(state.isLive, state.durationMs) {
                if (state.isLive || state.durationMs <= 0L) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { startOffset ->
                        hostView.parent?.requestDisallowInterceptTouchEvent(true)
                        hostView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        isScrubbing = true
                        val fraction = fractionForX(startOffset.x)
                        scrubFraction = fraction
                        callbacks.onScrubStart(fraction)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val next = fractionForX(change.position.x)
                        if (next != scrubFraction) {
                            scrubFraction = next
                            callbacks.onScrubPreview(next)
                        }
                    },
                    onDragEnd = {
                        val finalFraction = scrubFraction
                        isScrubbing = false
                        hostView.parent?.requestDisallowInterceptTouchEvent(false)
                        callbacks.onSeekTo(finalFraction)
                    },
                    onDragCancel = {
                        isScrubbing = false
                        hostView.parent?.requestDisallowInterceptTouchEvent(false)
                        callbacks.onScrubCancel()
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val trackStrokePx = 3.5.dp.toPx()
            val thumbRadiusPx = 6.dp.toPx()
            val centerY = size.height * 0.5f
            val startX = thumbRadiusPx
            val endX = (size.width - thumbRadiusPx).coerceAtLeast(startX)
            val thumbX = startX + (endX - startX) * displayProgress

            drawLine(
                color = inactiveTrackColor,
                start = Offset(startX, centerY),
                end = Offset(endX, centerY),
                strokeWidth = trackStrokePx,
                cap = StrokeCap.Round
            )

            if (thumbX > startX) {
                drawLine(
                    color = activeTrackColor,
                    start = Offset(startX, centerY),
                    end = Offset(thumbX, centerY),
                    strokeWidth = trackStrokePx,
                    cap = StrokeCap.Round
                )
            }

            if (!state.isLive) {
                drawCircle(
                    color = activeTrackColor,
                    radius = thumbRadiusPx,
                    center = Offset(thumbX, centerY)
                )
            }
        }
    }
}

object MeeTuneWavySeekBinder {
    @JvmStatic
    fun bind(view: ComposeView, state: MeeTuneSeekState, callbacks: MeeTuneSeekCallbacks) {
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        view.setContent {
            MeeTuneWavySeekBar(state = state, callbacks = callbacks)
        }
    }
}
