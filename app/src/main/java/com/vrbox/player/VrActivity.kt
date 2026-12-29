package com.vrbox.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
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
        val r = VrRenderer(this, prefs, head)
        val s = VrSession(this, prefs, r, head)
        r.delegate = s
        renderer = r
        session = s

        val view = GLSurfaceView(this)
        view.setEGLContextClientVersion(3)
        view.preserveEGLContextOnPause = true
        view.setRenderer(r)
        view.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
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
        if (hasFocus) hideSystemBars()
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
