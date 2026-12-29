package com.vrbox.player.hand

import kotlin.math.abs

/**
 * Turns a stream of hand observations into gestures. Runs on the render thread, once per frame.
 *
 *  - pinch (thumb + index)                 = click
 *  - pinch and move                        = drag / scroll
 *  - open palm held 1 second               = show / hide menu (toggle)
 *  - closed fist held 1 second             = recenter view
 *  - quick left / right swipe (open hand)  = back / forward
 */
class GestureEngine {

    enum class Swipe { NONE, LEFT, RIGHT }

    class Output {
        /** A hand was seen within the last 350 ms. */
        var handActive = false
        /** The index fingertip is usable as a cursor. */
        var cursorValid = false
        var cursorX = 0f
        var cursorY = 0f

        var pinchDown = false
        var pinchStarted = false
        var pinchEnded = false
        /** True once the pinch has moved far enough to be a drag instead of a click. */
        var dragging = false
        /** Cursor movement (image units) while pinching, per frame. */
        var dragDx = 0f
        var dragDy = 0f

        /** Two-finger scroll: finger moved up gives a positive value. */
        var scrollDy = 0f
        /** Cursor movement per frame (image units). */
        var cursorDx = 0f
        var cursorDy = 0f

        var palmToggle = false
        var fistToggle = false
        var swipe = Swipe.NONE
        var lastHandSeenMs = 0L
        var pinchRatio = 9f
    }

    private val out = Output()

    private var pinchDown = false
    private var pinchStartX = 0f
    private var pinchStartY = 0f
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var dragOriginX = 0f
    private var dragOriginY = 0f

    private var palmStart = 0L
    private var palmArmed = true
    private var palmReleaseTime = 0L

    private var fistStart = 0L
    private var fistArmed = true
    private var fistReleaseTime = 0L

    private var swipeStartTime = 0L
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeCooldownUntil = 0L
    private var swipeTracking = false

    private var lastHandTime = 0L
    private var prevCursorX = Float.NaN
    private var prevCursorY = Float.NaN
    private var twoFingerPrev = false
    private var twoFingerLastY = 0f

    fun reset() {
        pinchDown = false
        lastX = Float.NaN
        lastY = Float.NaN
        palmStart = 0L
        fistStart = 0L
        swipeTracking = false
        lastHandTime = 0L
    }

    fun update(obs: HandObservation?, now: Long): Output {
        // Reset per-frame events
        out.pinchStarted = false
        out.pinchEnded = false
        out.palmToggle = false
        out.fistToggle = false
        out.swipe = Swipe.NONE
        out.dragDx = 0f
        out.dragDy = 0f
        out.scrollDy = 0f
        out.cursorDx = 0f
        out.cursorDy = 0f

        val fresh = obs != null && obs.found && now - obs.timeMs < 350
        out.handActive = fresh
        out.cursorValid = fresh
        if (fresh && obs != null) {
            lastHandTime = obs.timeMs
            out.cursorX = obs.indexX
            out.cursorY = obs.indexY
            out.pinchRatio = obs.pinchRatio
        }
        out.lastHandSeenMs = lastHandTime

        if (!fresh || obs == null) {
            if (pinchDown) {
                pinchDown = false
                out.pinchEnded = true
                out.dragging = false
            }
            out.pinchDown = false
            lastX = Float.NaN
            lastY = Float.NaN
            prevCursorX = Float.NaN
            prevCursorY = Float.NaN
            twoFingerPrev = false
            palmStart = 0L
            fistStart = 0L
            swipeTracking = false
            return out
        }

        val x = obs.indexX
        val y = obs.indexY

        // cursor movement (for last-input-wins against the mouse)
        if (!prevCursorX.isNaN()) {
            out.cursorDx = x - prevCursorX
            out.cursorDy = y - prevCursorY
        }
        prevCursorX = x
        prevCursorY = y

        // ---------- two-finger scroll (index + middle up, move up / down in the air) ----------
        if (obs.twoFinger && !pinchDown) {
            if (twoFingerPrev) {
                val dy = twoFingerLastY - y
                if (abs(dy) < 0.20f) out.scrollDy = dy
            }
            twoFingerLastY = y
            twoFingerPrev = true
        } else {
            twoFingerPrev = false
        }

        // ---------- pinch: click / drag ----------
        val wasPinch = pinchDown
        if (!pinchDown) {
            if (obs.pinchRatio < 0.36f) {
                pinchDown = true
                pinchStartX = x
                pinchStartY = y
                dragOriginX = x
                dragOriginY = y
                out.pinchStarted = true
            }
        } else {
            if (obs.pinchRatio > 0.52f) {
                pinchDown = false
                out.pinchEnded = true
                out.dragging = false
            }
        }
        out.pinchDown = pinchDown
        if (pinchDown) {
            val movedX = x - dragOriginX
            val movedY = y - dragOriginY
            if (abs(movedX) + abs(movedY) > 0.018f) out.dragging = true
            if (!lastX.isNaN()) {
                out.dragDx = x - lastX
                out.dragDy = y - lastY
            }
        } else if (wasPinch) {
            out.dragging = false
        }
        lastX = x
        lastY = y

        // ---------- open palm held 1 s: menu toggle ----------
        val palmNow = obs.palmOpen && !pinchDown
        if (palmNow) {
            if (palmStart == 0L) palmStart = now
            if (palmArmed && now - palmStart >= PALM_HOLD_MS) {
                out.palmToggle = true
                palmArmed = false
            }
        } else {
            if (palmStart != 0L) palmReleaseTime = now
            palmStart = 0L
            if (!palmArmed && now - palmReleaseTime > 250) palmArmed = true
        }

        // ---------- fist held 1 s: recenter ----------
        val fistNow = obs.fist && !pinchDown
        if (fistNow) {
            if (fistStart == 0L) fistStart = now
            if (fistArmed && now - fistStart >= FIST_HOLD_MS) {
                out.fistToggle = true
                fistArmed = false
            }
        } else {
            if (fistStart != 0L) fistReleaseTime = now
            fistStart = 0L
            if (!fistArmed && now - fistReleaseTime > 250) fistArmed = true
        }

        // ---------- swipe left / right with an open hand ----------
        if (now >= swipeCooldownUntil && obs.palmOpen && !pinchDown && !fistNow) {
            if (!swipeTracking) {
                swipeTracking = true
                swipeStartTime = now
                swipeStartX = x
                swipeStartY = y
            } else {
                val dt = now - swipeStartTime
                val dx = x - swipeStartX
                val dy = y - swipeStartY
                if (dt > 500) {
                    // Too slow: restart the window from here.
                    swipeStartTime = now
                    swipeStartX = x
                    swipeStartY = y
                } else if (abs(dx) > SWIPE_DISTANCE && abs(dy) < SWIPE_MAX_DY && abs(dx) > abs(dy) * 1.8f) {
                    out.swipe = if (dx > 0) Swipe.RIGHT else Swipe.LEFT
                    swipeCooldownUntil = now + 700
                    swipeTracking = false
                }
            }
        } else {
            swipeTracking = false
        }
        return out
    }

    companion object {
        const val PALM_HOLD_MS = 1000L
        const val FIST_HOLD_MS = 1000L
        const val SWIPE_DISTANCE = 0.20f
        const val SWIPE_MAX_DY = 0.16f
    }
}
