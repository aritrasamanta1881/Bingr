package com.example.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import kotlin.math.abs
import kotlin.math.roundToInt

enum class FullscreenGestureType {
    BRIGHTNESS,
    VOLUME,
}

data class FullscreenGestureState(
    val type: FullscreenGestureType = FullscreenGestureType.VOLUME,
    val percent: Int = 0,
    val isActive: Boolean = false,
    val isVisible: Boolean = false,
)

/**
 * Pure-Kotlin geometry and clamping helpers for fullscreen brightness/volume vertical swipes.
 */
object FullscreenGestureMath {
    const val MIN_BRIGHTNESS = 0.01f
    const val MAX_BRIGHTNESS = 1.0f
    const val VERTICAL_DOMINANCE_RATIO = 1.35f
    const val SWIPE_FULL_RANGE_FRACTION = 0.65f
    const val INDICATOR_AUTO_HIDE_DELAY_MS = 800L

    fun isInsideEdgeExclusionZone(
        downY: Float,
        containerHeight: Float,
        edgeExclusionPx: Float,
    ): Boolean {
        if (containerHeight <= 0f) return true
        val safeEdge = edgeExclusionPx.coerceAtMost(containerHeight * 0.25f)
        return downY < safeEdge || downY > (containerHeight - safeEdge)
    }

    fun resolveSide(downX: Float, containerWidth: Float): FullscreenGestureType =
        if (downX < containerWidth / 2f) {
            FullscreenGestureType.BRIGHTNESS
        } else {
            FullscreenGestureType.VOLUME
        }

    fun isVerticalSwipe(absDx: Float, absDy: Float, touchSlopPx: Float): Boolean {
        if (absDy < touchSlopPx) return false
        return absDy > absDx * VERTICAL_DOMINANCE_RATIO
    }

    fun isHorizontalOrNonVerticalDrag(absDx: Float, absDy: Float, touchSlopPx: Float): Boolean {
        if (maxOf(absDx, absDy) < touchSlopPx) return false
        return !isVerticalSwipe(absDx, absDy, touchSlopPx)
    }

    fun computeAdjustedFraction(
        startFraction: Float,
        deltaYUp: Float,
        containerHeight: Float,
        minFraction: Float,
        maxFraction: Float = 1.0f,
    ): Float {
        val fullRangePx = (containerHeight * SWIPE_FULL_RANGE_FRACTION).coerceAtLeast(1f)
        return (startFraction + deltaYUp / fullRangePx).coerceIn(minFraction, maxFraction)
    }

    fun computeBrightnessPercent(brightness: Float): Int =
        (brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS) * 100f).roundToInt().coerceIn(1, 100)

    fun computeVolumeIndex(fraction: Float, maxVolume: Int): Int {
        if (maxVolume <= 0) return 0
        return (fraction.coerceIn(0f, 1f) * maxVolume).roundToInt().coerceIn(0, maxVolume)
    }

    fun computeVolumePercent(volumeIndex: Int, maxVolume: Int): Int {
        if (maxVolume <= 0) return 0
        return ((volumeIndex.toFloat() / maxVolume.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    }
}

internal fun Context.findHostActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

internal fun resetWindowBrightness(context: Context) {
    runCatching {
        val activity = context.findHostActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val window = activity.window ?: return
        val attrs = window.attributes ?: return
        if (attrs.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
            attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = attrs
        }
    }
}

/**
 * Fullscreen-only container that intercepts clean vertical swipes on the left half (brightness)
 * and right half (media volume) while letting taps, double-taps, horizontal seeking, and system
 * top/bottom edge swipes pass straight through to the HTML5 player and OS.
 */
class FullscreenGestureFrameLayout(
    context: Context,
    private val hostWindow: Window?,
    private val onGestureUpdate: (FullscreenGestureType, Int) -> Unit,
    private val onGestureEnd: () -> Unit,
) : FrameLayout(context) {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val density = context.resources.displayMetrics.density
    private val touchSlopPx =
        maxOf(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), 10f * density)
    private val edgeExclusionPx = 36f * density

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var gestureStartY = 0f
    private var isSwiping = false
    private var gestureRejected = false
    private var activeType = FullscreenGestureType.VOLUME
    private var startFraction = 0.5f
    private var maxVolume = 15
    private var lastAppliedVolumeIndex = -1
    private var lastAppliedBrightness = -1f

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetGestureFlags()
                activePointerId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                gestureRejected = FullscreenGestureMath.isInsideEdgeExclusionZone(
                    downY = downY,
                    containerHeight = height.toFloat(),
                    edgeExclusionPx = edgeExclusionPx,
                )
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                gestureRejected = true
                if (isSwiping) {
                    finishSwipe()
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (gestureRejected || ev.pointerCount > 1) return false
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return false

                val x = ev.getX(pointerIndex)
                val y = ev.getY(pointerIndex)
                val absDx = abs(x - downX)
                val absDy = abs(y - downY)

                if (FullscreenGestureMath.isHorizontalOrNonVerticalDrag(absDx, absDy, touchSlopPx)) {
                    gestureRejected = true
                    return false
                }

                if (FullscreenGestureMath.isVerticalSwipe(absDx, absDy, touchSlopPx)) {
                    beginSwipe(x = downX, startY = y)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isSwiping) {
                    finishSwipe()
                } else {
                    resetGestureFlags()
                }
                return false
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isSwiping) {
            return super.onTouchEvent(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                finishSwipe()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) {
                    finishSwipe()
                    return true
                }
                applySwipeAt(event.getY(pointerIndex))
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                finishSwipe()
                return true
            }
        }
        return true
    }

    private fun beginSwipe(x: Float, startY: Float) {
        activeType = FullscreenGestureMath.resolveSide(x, width.toFloat())
        gestureStartY = startY
        isSwiping = true
        lastAppliedVolumeIndex = -1
        lastAppliedBrightness = -1f
        parent?.requestDisallowInterceptTouchEvent(true)

        when (activeType) {
            FullscreenGestureType.BRIGHTNESS -> {
                startFraction = readCurrentBrightness()
                lastAppliedBrightness = startFraction
                onGestureUpdate(
                    FullscreenGestureType.BRIGHTNESS,
                    FullscreenGestureMath.computeBrightnessPercent(startFraction),
                )
            }

            FullscreenGestureType.VOLUME -> {
                val manager = audioManager
                val streamMax = runCatching {
                    manager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
                }.getOrDefault(0)
                maxVolume = streamMax.coerceAtLeast(1)
                val currentVol = runCatching {
                    manager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
                }.getOrDefault(0)
                startFraction = if (streamMax > 0) {
                    (currentVol.toFloat() / streamMax.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                lastAppliedVolumeIndex = currentVol
                onGestureUpdate(
                    FullscreenGestureType.VOLUME,
                    FullscreenGestureMath.computeVolumePercent(currentVol, streamMax),
                )
            }
        }
    }

    private fun applySwipeAt(currentY: Float) {
        val deltaYUp = gestureStartY - currentY
        when (activeType) {
            FullscreenGestureType.BRIGHTNESS -> {
                val targetBrightness = FullscreenGestureMath.computeAdjustedFraction(
                    startFraction = startFraction,
                    deltaYUp = deltaYUp,
                    containerHeight = height.toFloat(),
                    minFraction = FullscreenGestureMath.MIN_BRIGHTNESS,
                    maxFraction = FullscreenGestureMath.MAX_BRIGHTNESS,
                )
                val shouldUpdateWindow = lastAppliedBrightness < 0f ||
                    abs(targetBrightness - lastAppliedBrightness) >= 0.004f ||
                    targetBrightness == FullscreenGestureMath.MIN_BRIGHTNESS ||
                    targetBrightness == FullscreenGestureMath.MAX_BRIGHTNESS
                if (shouldUpdateWindow) {
                    lastAppliedBrightness = targetBrightness
                    runCatching {
                        val activity = context.findHostActivity()
                        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                            hostWindow?.let { window ->
                                val attrs = window.attributes
                                attrs.screenBrightness = targetBrightness
                                window.attributes = attrs
                            }
                        }
                    }
                    onGestureUpdate(
                        FullscreenGestureType.BRIGHTNESS,
                        FullscreenGestureMath.computeBrightnessPercent(targetBrightness),
                    )
                }
            }

            FullscreenGestureType.VOLUME -> {
                val manager = audioManager ?: return
                val streamMax = runCatching {
                    manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                }.getOrDefault(0)
                if (streamMax <= 0) return

                val targetFraction = FullscreenGestureMath.computeAdjustedFraction(
                    startFraction = startFraction,
                    deltaYUp = deltaYUp,
                    containerHeight = height.toFloat(),
                    minFraction = 0f,
                    maxFraction = 1f,
                )
                val targetIndex = FullscreenGestureMath.computeVolumeIndex(targetFraction, streamMax)
                if (targetIndex != lastAppliedVolumeIndex) {
                    lastAppliedVolumeIndex = targetIndex
                    try {
                        manager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIndex, 0)
                    } catch (_: Exception) {
                        // Ignore OEM AudioService/DND restrictions so playback never crashes.
                    }
                }
                onGestureUpdate(
                    FullscreenGestureType.VOLUME,
                    FullscreenGestureMath.computeVolumePercent(targetIndex, streamMax),
                )
            }
        }
    }

    private fun readCurrentBrightness(): Float {
        val currentAttr = runCatching {
            hostWindow?.attributes?.screenBrightness
        }.getOrNull() ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (currentAttr >= FullscreenGestureMath.MIN_BRIGHTNESS) {
            return currentAttr.coerceIn(
                FullscreenGestureMath.MIN_BRIGHTNESS,
                FullscreenGestureMath.MAX_BRIGHTNESS,
            )
        }
        val systemSetting = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()
        return if (systemSetting != null) {
            (systemSetting / 255f).coerceIn(
                FullscreenGestureMath.MIN_BRIGHTNESS,
                FullscreenGestureMath.MAX_BRIGHTNESS,
            )
        } else {
            0.5f
        }
    }

    private fun finishSwipe() {
        val wasSwiping = isSwiping
        resetGestureFlags()
        if (wasSwiping) {
            onGestureEnd()
        }
    }

    private fun resetGestureFlags() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isSwiping = false
        gestureRejected = false
        lastAppliedVolumeIndex = -1
        lastAppliedBrightness = -1f
    }
}

/**
 * Minimal translucent floating pill showing brightness or volume feedback during fullscreen swipes.
 * Automatically fades out ~800ms after the user lifts their finger and never intercepts touches.
 */
@Composable
fun BingrFullscreenGestureIndicator(
    state: FullscreenGestureState,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = state.isVisible,
        enter = fadeIn(tween(110)) + scaleIn(initialScale = 0.94f, animationSpec = tween(140)),
        exit = fadeOut(tween(220)),
        modifier = modifier,
    ) {
        val icon = when (state.type) {
            FullscreenGestureType.BRIGHTNESS -> when {
                state.percent < 35 -> Icons.Rounded.BrightnessLow
                state.percent <= 70 -> Icons.Rounded.BrightnessMedium
                else -> Icons.Rounded.BrightnessHigh
            }

            FullscreenGestureType.VOLUME -> when {
                state.percent <= 0 -> Icons.AutoMirrored.Rounded.VolumeOff
                state.percent <= 50 -> Icons.AutoMirrored.Rounded.VolumeDown
                else -> Icons.AutoMirrored.Rounded.VolumeUp
            }
        }
        val label = when (state.type) {
            FullscreenGestureType.BRIGHTNESS ->
                stringResource(R.string.gesture_brightness_label, state.percent)

            FullscreenGestureType.VOLUME ->
                stringResource(R.string.gesture_volume_label, state.percent)
        }

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color.Black.copy(alpha = 0.72f),
            modifier = Modifier
                .border(
                    width = 0.75.dp,
                    color = Color.White.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(20.dp),
                )
                .testTag("fullscreen_gesture_indicator"),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .width(172.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        maxLines = 1,
                    )
                }

                LinearProgressIndicator(
                    progress = { (state.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.White.copy(alpha = 0.24f),
                    strokeCap = StrokeCap.Round,
                )
            }
        }
    }
}
