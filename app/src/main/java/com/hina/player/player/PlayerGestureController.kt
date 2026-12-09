package com.hina.player.player

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.sign

/**
 * Handles player touch gestures:
 * - Single tap -> toggle overlay controls (Req #8)
 * - Double tap -> toggle play/pause (Req #14)
 * - Horizontal slide -> scrub video forward/backward (Req #15):
 *     a. Ignores small initial movement (dead zone) to distinguish cleanly from normal taps.
 *     b. Sliding half the screen width (center to edge) moves ~2 minutes (120,000 ms).
 */
class PlayerGestureController(
    context: Context,
    private val onSingleTap: () -> Unit,
    private val onDoubleTap: () -> Unit,
    private val getCurrentPositionMs: () -> Long,
    private val getDurationMs: () -> Long,
    private val onSeekDragStart: () -> Unit,
    private val onSeekDragUpdate: (targetPositionMs: Long, deltaMs: Long, durationMs: Long) -> Unit,
    private val onSeekDragEnd: (targetPositionMs: Long) -> Unit,
    private val onSeekDragCancel: () -> Unit,
) : View.OnTouchListener {

    private val density = context.resources.displayMetrics.density
    private val scaledTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // Dead zone (~36dp, at least 2x system touch slop) so slight finger jitter on normal tap is ignored
    private val deadZonePx = maxOf(scaledTouchSlop * 2f, DEAD_ZONE_DP * density)
    private val verticalEdgeGuardPx = VERTICAL_EDGE_GUARD_DP * density
    private val horizontalEdgeGuardPx = HORIZONTAL_EDGE_GUARD_DP * density

    private var systemGestureLeftPx = 0f
    private var systemGestureRightPx = 0f

    private var downX = 0f
    private var downY = 0f
    private var ignoreSlideSeek = false
    private var isHorizontalSeeking = false
    private var seekStartPositionMs = 0L
    private var seekDurationMs = 0L
    private var previewPositionMs = 0L

    fun updateSystemGestureInsets(leftPx: Int, rightPx: Int) {
        systemGestureLeftPx = leftPx.coerceAtLeast(0).toFloat()
        systemGestureRightPx = rightPx.coerceAtLeast(0).toFloat()
    }

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!isHorizontalSeeking) {
                    onSingleTap()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isHorizontalSeeking) {
                    onDoubleTap()
                }
                return true
            }
        }
    )

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                isHorizontalSeeking = false
                // Ignore slide-seek when starting near left/right edges (swipe-back zone) or top/bottom system bar edges
                val leftGuard = maxOf(horizontalEdgeGuardPx, systemGestureLeftPx)
                val rightGuard = maxOf(horizontalEdgeGuardPx, systemGestureRightPx)
                ignoreSlideSeek = isStartInEdgeGuardZone(
                    downX = event.x,
                    downY = event.y,
                    viewWidth = v.width.toFloat(),
                    viewHeight = v.height.toFloat(),
                    leftGuardPx = leftGuard,
                    rightGuardPx = rightGuard,
                    verticalGuardPx = verticalEdgeGuardPx,
                )
                gestureDetector.onTouchEvent(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (ignoreSlideSeek || event.pointerCount > 1) {
                    gestureDetector.onTouchEvent(event)
                    return true
                }

                val dx = event.x - downX
                val dy = event.y - downY

                if (!isHorizontalSeeking) {
                    // Activate horizontal seek only after surpassing the dead zone with clear horizontal intent
                    if (abs(dx) > deadZonePx && abs(dx) > abs(dy) * HORIZONTAL_DOMINANCE_RATIO) {
                        val dur = getDurationMs()
                        if (dur > 0L) {
                            isHorizontalSeeking = true
                            seekStartPositionMs = getCurrentPositionMs().coerceAtLeast(0L)
                            seekDurationMs = dur
                            previewPositionMs = seekStartPositionMs
                            // Cancel pending tap/double-tap recognition
                            val cancelEvent = MotionEvent.obtain(event).apply {
                                action = MotionEvent.ACTION_CANCEL
                            }
                            gestureDetector.onTouchEvent(cancelEvent)
                            cancelEvent.recycle()
                            onSeekDragStart()
                        }
                    } else {
                        gestureDetector.onTouchEvent(event)
                    }
                }

                if (isHorizontalSeeking) {
                    val deltaMs = calculateSeekDeltaMs(
                        dxPx = dx,
                        deadZonePx = deadZonePx,
                        viewWidthPx = v.width.toFloat(),
                    )
                    previewPositionMs = (seekStartPositionMs + deltaMs).coerceIn(0L, seekDurationMs)
                    val clampedDelta = previewPositionMs - seekStartPositionMs
                    onSeekDragUpdate(previewPositionMs, clampedDelta, seekDurationMs)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (isHorizontalSeeking) {
                    isHorizontalSeeking = false
                    onSeekDragEnd(previewPositionMs)
                } else {
                    gestureDetector.onTouchEvent(event)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (isHorizontalSeeking) {
                    isHorizontalSeeking = false
                    onSeekDragCancel()
                } else {
                    gestureDetector.onTouchEvent(event)
                }
                return true
            }
        }
        return gestureDetector.onTouchEvent(event)
    }

    companion object {
        const val HALF_SCREEN_SEEK_MS = 120_000L // 2 minutes for center-to-edge slide
        private const val DEAD_ZONE_DP = 36f
        private const val VERTICAL_EDGE_GUARD_DP = 20f
        private const val HORIZONTAL_EDGE_GUARD_DP = 48f
        private const val HORIZONTAL_DOMINANCE_RATIO = 1.3f

        /**
         * Returns true if the touch started inside the left/right swipe-back guard zone
         * or the top/bottom system bar edge zone, so horizontal slide-seek should be ignored.
         */
        fun isStartInEdgeGuardZone(
            downX: Float,
            downY: Float,
            viewWidth: Float,
            viewHeight: Float,
            leftGuardPx: Float,
            rightGuardPx: Float,
            verticalGuardPx: Float,
        ): Boolean {
            if (viewWidth <= 0f || viewHeight <= 0f) return true
            val nearHorizontalEdge = downX < leftGuardPx || downX > (viewWidth - rightGuardPx)
            val nearVerticalEdge = downY < verticalGuardPx || downY > (viewHeight - verticalGuardPx)
            return nearHorizontalEdge || nearVerticalEdge
        }

        /**
         * Pure math helper for horizontal drag-to-seek:
         * - Movements within deadZonePx produce 0 ms.
         * - Sliding from center to edge (half screen width) moves ~120,000 ms (2 minutes).
         */
        fun calculateSeekDeltaMs(
            dxPx: Float,
            deadZonePx: Float,
            viewWidthPx: Float,
        ): Long {
            val absDx = abs(dxPx)
            if (absDx <= deadZonePx || viewWidthPx <= 0f) return 0L
            val effectiveDx = (absDx - deadZonePx) * sign(dxPx)
            val effectiveSpan = ((viewWidthPx / 2f) - deadZonePx).coerceAtLeast(1f)
            return ((effectiveDx / effectiveSpan) * HALF_SCREEN_SEEK_MS).toLong()
        }
    }
}
