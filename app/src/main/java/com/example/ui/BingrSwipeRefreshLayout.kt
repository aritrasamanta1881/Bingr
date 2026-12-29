package com.example.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Lightweight native ViewGroup wrapper that adds reliable pull-to-refresh gestures over a WebView
 * without needing external SwipeRefreshLayout dependencies. Disables interception whenever
 * refresh is disabled (e.g., fullscreen video), while the WebView is scrolled down (scrollY > 0),
 * during multi-touch zoom, or on horizontal swipes.
 */
class BingrSwipeRefreshLayout(context: Context) : FrameLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = context.resources.displayMetrics.density
    private val triggerDistancePx = TRIGGER_DISTANCE_DP * density
    private val maxPullDistancePx = MAX_PULL_DISTANCE_DP * density
    private val settleInterpolator = DecelerateInterpolator(2f)

    private var webView: WebView? = null
    private var startX = 0f
    private var startY = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var isDragging = false
    private var ignoreCurrentGesture = false
    private var currentPullPx = 0f
    private var settleAnimator: ValueAnimator? = null

    var isRefreshEnabled: Boolean = true
        set(value) {
            field = value
            if (!value && isDragging) {
                isDragging = false
                ignoreCurrentGesture = true
                animatePullTo(0f)
            }
        }

    var isRefreshing: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                animatePullTo(triggerDistancePx)
            } else {
                animatePullTo(0f)
            }
        }

    var onRefreshListener: (() -> Unit)? = null
    var onPullFractionChanged: ((Float) -> Unit)? = null

    fun attachWebView(view: WebView) {
        if (webView === view) return
        webView = view
        removeAllViews()
        addView(
            view,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            ),
        )
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isRefreshEnabled || isRefreshing || !isEnabled) {
            return false
        }

        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            cancelSettleAnimator()
            activePointerId = ev.getPointerId(0)
            startX = ev.x
            startY = ev.y
            isDragging = false
            ignoreCurrentGesture = canChildScrollUp()
            return false
        }

        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // Do not hijack pinch-to-zoom or multi-touch gestures
            ignoreCurrentGesture = true
            isDragging = false
            return false
        }

        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            isDragging = false
            ignoreCurrentGesture = false
            return false
        }

        if (ignoreCurrentGesture || ev.pointerCount > 1) {
            return false
        }

        if (action == MotionEvent.ACTION_MOVE) {
            val pointerIndex = ev.findPointerIndex(activePointerId)
            if (pointerIndex < 0) return false

            val dx = ev.getX(pointerIndex) - startX
            val dy = ev.getY(pointerIndex) - startY

            if (canChildScrollUp() || dy < -touchSlop) {
                ignoreCurrentGesture = true
                return false
            }

            if (dy > touchSlop && abs(dy) > abs(dx) * VERTICAL_BIAS_RATIO) {
                isDragging = true
                startY = ev.getY(pointerIndex)
                return true
            }
        }

        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isRefreshEnabled || isRefreshing || !isEnabled) {
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                startY = ev.y
                isDragging = false
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                finishDrag(shouldTrigger = false)
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex < 0) return false

                val rawDy = (ev.getY(pointerIndex) - startY).coerceAtLeast(0f)
                val damped = (rawDy * DAMPING_FACTOR).coerceAtMost(maxPullDistancePx)
                updatePullPx(damped)
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDragging) return false
                val shouldTrigger = currentPullPx >= triggerDistancePx
                finishDrag(shouldTrigger = shouldTrigger)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    finishDrag(shouldTrigger = false)
                }
                return true
            }
        }

        return super.onTouchEvent(ev)
    }

    private fun finishDrag(shouldTrigger: Boolean) {
        isDragging = false
        ignoreCurrentGesture = false
        activePointerId = MotionEvent.INVALID_POINTER_ID

        if (shouldTrigger && !isRefreshing) {
            isRefreshing = true
            onRefreshListener?.invoke()
        } else {
            animatePullTo(0f)
        }
    }

    private fun canChildScrollUp(): Boolean {
        val wv = webView ?: return false
        return wv.scrollY > 0 || wv.canScrollVertically(-1)
    }

    private fun updatePullPx(px: Float) {
        currentPullPx = px
        val fraction = (px / triggerDistancePx).coerceIn(0f, maxPullDistancePx / triggerDistancePx)
        onPullFractionChanged?.invoke(fraction)
    }

    private fun animatePullTo(targetPx: Float) {
        cancelSettleAnimator()
        val start = currentPullPx
        if (abs(start - targetPx) < 0.5f) {
            updatePullPx(targetPx)
            return
        }
        settleAnimator = ValueAnimator.ofFloat(start, targetPx).apply {
            duration = SETTLE_DURATION_MS
            interpolator = settleInterpolator
            addUpdateListener { anim ->
                updatePullPx(anim.animatedValue as Float)
            }
            start()
        }
    }

    private fun cancelSettleAnimator() {
        settleAnimator?.cancel()
        settleAnimator = null
    }

    override fun onDetachedFromWindow() {
        cancelSettleAnimator()
        onRefreshListener = null
        onPullFractionChanged = null
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TRIGGER_DISTANCE_DP = 72f
        private const val MAX_PULL_DISTANCE_DP = 128f
        private const val DAMPING_FACTOR = 0.5f
        private const val VERTICAL_BIAS_RATIO = 1.25f
        private const val SETTLE_DURATION_MS = 200L
    }
}
