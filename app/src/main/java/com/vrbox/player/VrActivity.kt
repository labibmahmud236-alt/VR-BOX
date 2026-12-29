package com.vrbox.player

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.vrbox.player.core.AppPrefs
import com.vrbox.player.vr.HeadTracker
import com.vrbox.player.vr.VrRenderer
import com.vrbox.player.vr.VrSession

/**
 * Thread-safe mouse state shared between the Android input callbacks (main thread) and the
 * session on the GL thread.
 */
class MouseInput {
    /** Pointer position on the phone screen, 0..1. */
    @Volatile var x = 0.5f
    @Volatile var y = 0.5f
    /** SystemClock.uptimeMillis() of the last mouse event (move, button or wheel). */
    @Volatile var lastEventMs = 0L
    /** Primary (left) button held. */
    @Volatile var down = false

    private var scrollAccum = 0f
    @Volatile private var rightPending = false

    @Synchronized fun addScroll(v: Float) {
        scrollAccum += v
    }

    @Synchronized fun consumeScroll(): Float {
        val s = scrollAccum
        scrollAccum = 0f
        return s
    }

    fun requestRightClick() {
        rightPending = true
    }

    @Synchronized fun consumeRightClick(): Boolean {
        val r = rightPending
        rightPending = false
        return r
    }

    fun updatePos(ev: MotionEvent, w: Int, h: Int) {
        if (w > 0 && h > 0) {
            x = (ev.x / w).coerceIn(0f, 1f)
            y = (ev.y / h).coerceIn(0f, 1f)
        }
    }
}

/**
 * GL surface that also accepts a Bluetooth (or USB) mouse.
 *
 * - moving/hovering the mouse moves the pointer
 * - left button = click / drag (same as the hand pinch)
 * - wheel = scroll lists, web pages and volume
 * - right button = back
 *
 * The system pointer is hidden; the VR cursor itself shows where the mouse points.
 */
class VrInputView(
    context: Context,
    private val mouse: MouseInput
) : GLSurfaceView(context) {

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        try {
            pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        } catch (_: Exception) {
        }
    }

    private fun isMouse(ev: MotionEvent): Boolean {
        val src = ev.source
        return (src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
            (src and InputDevice.SOURCE_TRACKBALL) == InputDevice.SOURCE_TRACKBALL
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        try {
            pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        } catch (_: Exception) {
        }
        return super.onHoverEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (isMouse(event)) {
            mouse.updatePos(event, width, height)
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE -> {
                    mouse.lastEventMs = SystemClock.uptimeMillis()
                    return true
                }
                MotionEvent.ACTION_SCROLL -> {
                    val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    val h = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                    if (v != 0f) mouse.addScroll(v)
                    if (h != 0f) mouse.addScroll(h)
                    mouse.lastEventMs = SystemClock.uptimeMillis()
                    return true
                }
                MotionEvent.ACTION_BUTTON_PRESS -> {
                    mouse.lastEventMs = SystemClock.uptimeMillis()
                    if (event.actionButton == MotionEvent.BUTTON_SECONDARY) {
                        mouse.requestRightClick()
                    } else {
                        mouse.down = true
                    }
                    return true
                }
                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    mouse.lastEventMs = SystemClock.uptimeMillis()
                    if (event.actionButton != MotionEvent.BUTTON_SECONDARY) mouse.down = false
                    return true
                }
            }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isMouse(event)) {
            mouse.updatePos(event, width, height)
            mouse.lastEventMs = SystemClock.uptimeMillis()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> mouse.down = true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mouse.down = false
            }
            return true
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Immersive stereo VR screen. All rendering happens in [VrRenderer]; all interaction logic
 * lives in [VrSession]. This activity only wires the pieces together and handles the lifecycle.
 */
class VrActivity : AppCompatActivity() {

    private var glView: GLSurfaceView? = null
    private var renderer: VrRenderer? = null
    private var session: VrSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Camera is required for hand tracking. Without it, go back to the 2D setup screen.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()

        val prefs = AppPrefs(this)
        val head = HeadTracker(this)
        val mouse = MouseInput()
        val r = VrRenderer(this, prefs, head)
        val s = VrSession(this, prefs, r, head, mouse)
        r.delegate = s
        renderer = r
        session = s

        val view = VrInputView(this, mouse)
        view.setEGLContextClientVersion(3)
        view.preserveEGLContextOnPause = true
        view.setRenderer(r)
        view.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        view.requestFocus()
        glView = view
        setContentView(view)
    }

    private fun hideSystemBars() {
        try {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (_: Exception) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
            glView?.requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
        session?.onResume()
    }

    override fun onPause() {
        session?.onPause()
        glView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        try {
            session?.onDestroy()
        } catch (_: Exception) {
        }
        try {
            renderer?.release()
        } catch (_: Exception) {
        }
        session = null
        renderer = null
        glView = null
        super.onDestroy()
    }
}
