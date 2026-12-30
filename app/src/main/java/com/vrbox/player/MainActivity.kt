package com.vrbox.player

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.vrbox.player.core.AppPrefs
import com.vrbox.player.core.CUSTOM_BACKGROUND_ID
import com.vrbox.player.hand.HandObservation
import com.vrbox.player.hand.HandTracker
import com.vrbox.player.media.VideoRepository
import com.vrbox.player.update.UpdateInfo
import com.vrbox.player.update.UpdateManager
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Normal 2D setup screen. Everything that needs Android system dialogs or permissions happens
 * here, once, before VR starts: permissions, all-files access, and hand calibration with a
 * live camera preview. Inside VR there are no system dialogs.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private lateinit var repo: VideoRepository

    private var statusViews = HashMap<String, TextView>()
    private var btnEnter: Button? = null
    private var calibrationTracker: HandTracker? = null
    private var calibrationOverlay: CalibrationOverlayView? = null
    private var calibrationStatus: TextView? = null
    private var calibrationActive = false
    private var root: FrameLayout? = null

    // in-app updater
    private lateinit var updateManager: UpdateManager
    private var updateChecking = false
    private var autoUpdateChecked = false
    private var updateDialog: AlertDialog? = null
    private var updateStatusView: TextView? = null
    private var checkUpdateBtn: Button? = null
    private var pendingUpdateInstall: File? = null

    // custom background picture
    private var pendingPickBg = false
    private var pickBgThenReturnToVr = false
    private var bgStatusView: TextView? = null

    private val bgPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            prefs.customBgUri = uri.toString()
            prefs.sceneId = CUSTOM_BACKGROUND_ID
            Toast.makeText(this, "Background picture saved. It will show inside VR.", Toast.LENGTH_SHORT).show()
            refreshBgStatus()
            if (pickBgThenReturnToVr) {
                pickBgThenReturnToVr = false
                startActivity(Intent(this, VrActivity::class.java))
            }
        } else {
            pickBgThenReturnToVr = false
        }
    }

    private fun launchBgPicker() {
        try {
            bgPicker.launch(arrayOf("image/*"))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open the picture picker: ${e.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshBgStatus() {
        val tv = bgStatusView ?: return
        tv.text = if (!prefs.customBgUri.isNullOrBlank()) {
            if (prefs.sceneId == CUSTOM_BACKGROUND_ID) "Background: your picture" else "Background: 360° scene (your picture is saved)"
        } else {
            "Background: 360° scene"
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        refreshStatus()
        maybeRequestAllFiles()
    }

    private val allFilesLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AppPrefs(this)
        repo = VideoRepository(this)
        updateManager = UpdateManager(this)
        hideSystemBars()
        root = FrameLayout(this)
        setContentView(root)
        if (intent.getBooleanExtra(EXTRA_CALIBRATE, false)) {
            showCalibration()
            intent.removeExtra(EXTRA_CALIBRATE)
        } else {
            showSetup()
        }
        if (intent.getBooleanExtra(EXTRA_PICK_BG, false)) {
            intent.removeExtra(EXTRA_PICK_BG)
            pickBgThenReturnToVr = true
            pendingPickBg = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_CALIBRATE, false)) {
            showCalibration()
        }
        if (intent.getBooleanExtra(EXTRA_PICK_BG, false)) {
            intent.removeExtra(EXTRA_PICK_BG)
            // Coming back from VR to pick a background picture: rebuild the 2D setup screen first.
            showSetup()
            pickBgThenReturnToVr = true
            pendingPickBg = true
        }
    }

    private fun hideSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val c = WindowCompat.getInsetsController(window, window.decorView)
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (_: Exception) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun textView(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setLineSpacing(0f, 1.15f)
        }
    }

    private fun button(text: String, bg: Int, fg: Int = Color.WHITE, sizeSp: Float = 16f): Button {
        return Button(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(fg)
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(bg)
            setOnClickListener { /* set by caller */ }
        }
    }

    // ------------------------------------------------------------------ setup screen

    private fun showSetup() {
        calibrationActive = false
        calibrationTracker?.stop()
        root?.removeAllViews()

        val scroll = ScrollView(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(28), dp(18), dp(28), dp(18))
        }
        scroll.addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- left column ----
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f))

        left.addView(textView("VR Box Player", 30f, 0xFFF2F6FF.toInt(), true))
        left.addView(textView("Your phone goes inside a simple VR box. Hand gestures in front of the REAR camera control everything inside VR.", 15f, 0xFFA9B6D0.toInt()))

        val notice = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF2A2412.toInt())
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), 0xFFFFC24B.toInt())
            }
        }
        notice.addView(textView("Important: the VR box needs an opening for the rear camera", 16f, 0xFFFFD98A.toInt(), true))
        notice.addView(textView("Cut or choose a box that leaves the back camera free. Hand tracking cannot work without it. Put the phone in landscape with the camera facing your hand.", 14f, 0xFFE8DCC0.toInt()))
        left.addView(notice, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        left.addView(textView("Device status", 17f, 0xFFF2F6FF.toInt(), true).apply {
            setPadding(0, dp(10), 0, dp(2))
        })
        for (key in listOf("camera", "videos", "allfiles", "mic", "gyro")) {
            val tv = textView("", 14f, 0xFFA9B6D0.toInt())
            statusViews[key] = tv
            left.addView(tv)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 3f
        }
        val bGrant = button("1. Grant permissions", 0xFF243152.toInt())
        bGrant.setOnClickListener { requestPermissions() }
        val bCal = button("2. Hand calibration", 0xFF243152.toInt())
        bCal.setOnClickListener { showCalibration() }
        btnEnter = button("Enter VR", 0xFF3D7BFF.toInt(), Color.WHITE, 18f).also {
            it.setOnClickListener { enterVr() }
        }
        btnRow.addView(bGrant, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(8) })
        btnRow.addView(bCal, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(8) })
        btnRow.addView(btnEnter, LinearLayout.LayoutParams(0, dp(50), 1f))
        left.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        // ---- update row: in-app updater (checks GitHub Releases) ----
        val updateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bUpdate = button("Check for updates", 0xFF243152.toInt(), sizeSp = 14f).also {
            it.setOnClickListener { checkForUpdate(auto = false) }
        }
        checkUpdateBtn = bUpdate
        updateRow.addView(bUpdate, LinearLayout.LayoutParams(dp(170), dp(42)))
        val status = textView("Version ${BuildConfig.VERSION_NAME}", 13f, 0xFF6F7C99.toInt()).apply {
            setPadding(dp(10), 0, 0, 0)
        }
        updateStatusView = status
        updateRow.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        left.addView(updateRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        // ---- background picture row ----
        val bgRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bPickBg = button("Choose background", 0xFF243152.toInt(), sizeSp = 14f).also {
            it.setOnClickListener {
                pickBgThenReturnToVr = false
                launchBgPicker()
            }
        }
        bgRow.addView(bPickBg, LinearLayout.LayoutParams(dp(170), dp(42)))
        val bgStatus = textView("", 13f, 0xFF6F7C99.toInt()).apply { setPadding(dp(10), 0, 0, 0) }
        bgStatusView = bgStatus
        bgRow.addView(bgStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        left.addView(bgRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        refreshBgStatus()

        left.addView(textView("Permissions are asked only once, here. Inside VR no Android dialog can appear, so video access and all-files access are needed for browsing and deleting videos.", 13f, 0xFF6F7C99.toInt()).apply {
            setPadding(0, dp(8), 0, 0)
        })

        // ---- right column ----
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), 0, 0, 0)
        }
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f))

        right.addView(textView("Hand control in VR", 18f, 0xFFF2F6FF.toInt(), true))
        val gestures = listOf(
            "A mouse-arrow cursor shows where your hand points. It stays visible in the air in front of the camera, even away from a screen",
            "Pinch (thumb + index finger)  —  click",
            "Pinch and move  —  drag sliders, scroll lists, pan web pages, seek videos",
            "Two fingers up (index + middle) and move up / down  —  scroll in the air",
            "Open palm held 1 second  —  show or hide the menu",
            "Swipe left / right with an open hand  —  back / forward (browser) or previous / next (video)",
            "Closed fist held 1 second  —  recenter the view",
            "Bluetooth mouse: move = pointer, left button = click / drag, wheel = scroll, right button = back",
            "No hand? Look at a button for 2 seconds  —  gaze cursor (turn it on in Settings)"
        )
        for (g in gestures) {
            right.addView(textView("•  $g", 14f, 0xFFC8D3EA.toInt()).apply { setPadding(0, dp(3), 0, 0) })
        }

        right.addView(textView("What you get", 18f, 0xFFF2F6FF.toInt(), true).apply { setPadding(0, dp(10), 0, 0) })
        val features = listOf(
            "Videos: all folders including Download, thumbnails, search, sort, resume, subtitles (.srt), 2D / 3D SBS / 180° / 360°",
            "YouTube in the built-in Firefox engine (GeckoView)",
            "Browser: tabs, bookmarks, history, in-VR English + বাংলা keyboard, voice typing, Firefox extension manager",
            "Backgrounds: 12 real 360° scenes (CC0 panoramas from Poly Haven) plus your own pictures from the phone",
            "Multi-screen: open 1–3 floating screens around you, each with its own content; move and resize each screen with your hand or mouse",
            "Settings: lens distortion, eye distance, screen size, distance, curve, brightness, hand speed, left/right hand, camera frame rate"
        )
        for (f in features) {
            right.addView(textView("•  $f", 14f, 0xFFC8D3EA.toInt()).apply { setPadding(0, dp(3), 0, 0) })
        }

        right.addView(textView("Credits: 360° panoramas from Poly Haven (CC0 1.0). Browser engine: Mozilla GeckoView. Hand tracking: Google MediaPipe (on-device). Video: Android Media3 ExoPlayer. See CREDITS.md for the full list.", 13f, 0xFF6F7C99.toInt()).apply {
            setPadding(0, dp(10), 0, 0)
        })

        root?.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        refreshStatus()
    }

    private fun refreshStatus() {
        fun set(key: String, label: String, ok: Boolean, extra: String = "") {
            val tv = statusViews[key] ?: return
            tv.text = (if (ok) "✓  " else "✗  ") + label + (if (extra.isNotEmpty()) "  —  $extra" else "")
            tv.setTextColor(if (ok) 0xFF35D07F.toInt() else 0xFFFF9A6B.toInt())
        }
        val cam = granted(Manifest.permission.CAMERA)
        set("camera", "Camera (hand tracking)", cam, if (cam) "" else "required")
        val vid = repo.hasVideoAccess()
        set("videos", "Video access", vid, if (vid) "" else "required for local videos")
        val all = repo.hasAllFilesAccess()
        set("allfiles", "All-files access", all, if (all) "delete without system dialogs" else "needed to delete videos inside VR")
        val mic = granted(Manifest.permission.RECORD_AUDIO)
        set("mic", "Microphone (voice typing)", mic, if (mic) "" else "optional")
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val gyro = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null || sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null
        set("gyro", "Head tracking sensor", gyro, if (gyro) "" else "no gyroscope found")
        btnEnter?.alpha = if (cam) 1f else 0.5f
    }

    private fun granted(p: String): Boolean = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        val list = ArrayList<String>()
        list.add(Manifest.permission.CAMERA)
        list.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            @Suppress("DEPRECATION")
            list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            @Suppress("DEPRECATION")
            list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val missing = list.filter { !granted(it) }
        if (missing.isEmpty()) {
            maybeRequestAllFiles()
            refreshStatus()
        } else {
            permLauncher.launch(missing.toTypedArray())
        }
    }

    /** All-files access lets the app delete videos without a system dialog (which VR cannot show). */
    private fun maybeRequestAllFiles() {
        if (Build.VERSION.SDK_INT < 30) return
        if (Environment.isExternalStorageManager()) return
        try {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            intent.data = Uri.parse("package:$packageName")
            allFilesLauncher.launch(intent)
        } catch (_: Exception) {
            try {
                allFilesLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
                Toast.makeText(this, "Allow all-files access in system settings for this app", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshBgStatus()
        if (pendingPickBg) {
            pendingPickBg = false
            launchBgPicker()
        }
        if (calibrationActive) startCalibrationCamera()
        // Check GitHub for a newer version on every launch; the update window opens if one exists.
        if (!autoUpdateChecked) {
            autoUpdateChecked = true
            checkForUpdate(auto = true)
        }
        // Continue an update that was waiting for the "install unknown apps" permission.
        val waiting = pendingUpdateInstall
        if (waiting != null && canInstallPackages()) {
            pendingUpdateInstall = null
            installApk(waiting)
        }
    }

    override fun onPause() {
        super.onPause()
        if (calibrationActive) calibrationTracker?.stop()
    }

    override fun onDestroy() {
        try {
            updateDialog?.dismiss()
        } catch (_: Exception) {
        }
        calibrationTracker?.close()
        calibrationTracker = null
        super.onDestroy()
    }

    private fun enterVr() {
        if (!granted(Manifest.permission.CAMERA)) {
            Toast.makeText(this, "Grant camera permission first", Toast.LENGTH_SHORT).show()
            return
        }
        if (!repo.hasVideoAccess() || !repo.hasAllFilesAccess()) {
            Toast.makeText(this, "Tip: grant video and all-files access so the Videos section works inside VR", Toast.LENGTH_LONG).show()
        }
        startActivity(Intent(this, VrActivity::class.java))
    }

    // ------------------------------------------------------------------ calibration screen

    private fun showCalibration() {
        calibrationActive = true
        root?.removeAllViews()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        // camera preview + landmark overlay
        val previewFrame = FrameLayout(this)
        val preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
        previewFrame.addView(preview, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val overlay = CalibrationOverlayView(this)
        previewFrame.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        previewFrame.setBackgroundColor(Color.BLACK)
        row.addView(previewFrame, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.15f))
        calibrationOverlay = overlay

        // controls
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), 0, 0, 0)
        }
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.85f))

        col.addView(textView("Hand calibration", 24f, 0xFFF2F6FF.toInt(), true))
        col.addView(textView("Hold your hand in front of the REAR camera at the same distance you will use inside the box. Move it left/right and up/down; the yellow crosshair is the cursor.", 14f, 0xFFA9B6D0.toInt()))
        calibrationStatus = textView("NO HAND", 18f, 0xFFFFC24B.toInt(), true).apply { setPadding(0, dp(8), 0, dp(2)) }
        col.addView(calibrationStatus)

        fun slider(label: String, min: Int, max: Int, value: Float, fmt: (Float) -> String, onChange: (Float) -> Unit) {
            val title = textView("$label: ${fmt(value)}", 15f, 0xFFF2F6FF.toInt(), true).apply { setPadding(0, dp(8), 0, 0) }
            val sb = SeekBar(this)
            sb.max = max - min
            sb.progress = (value - min).coerceIn(0f, (max - min).toFloat()).toInt()
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = (min + progress).toFloat()
                    title.text = "$label: ${fmt(v)}"
                    onChange(v)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
            col.addView(title)
            col.addView(sb)
        }

        slider("Hand reach (cursor range)", 40, 220, prefs.handRange * 100f, { String.format("%.1f×", it / 100f) }) {
            prefs.handRange = it / 100f
        }
        slider("Hand speed", 40, 220, prefs.handSensitivity * 100f, { String.format("%.1f×", it / 100f) }) {
            prefs.handSensitivity = it / 100f
        }
        slider("Cursor smoothing", 0, 100, prefs.handSmoothing * 100f, { "${it.toInt()}%" }) {
            prefs.handSmoothing = it / 100f
            calibrationTracker?.smoothing = prefs.handSmoothing
        }
        calibrationTracker?.let {
            it.smoothing = prefs.handSmoothing
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bBack = button("Back to VR", 0xFF3D7BFF.toInt())
        bBack.setOnClickListener {
            startActivity(Intent(this, VrActivity::class.java))
            finish()
        }
        val bHome = button("Setup screen", 0xFF243152.toInt())
        bHome.setOnClickListener { showSetup() }
        btnRow.addView(bBack, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(8) })
        btnRow.addView(bHome, LinearLayout.LayoutParams(0, dp(48), 1f))
        col.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        root?.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        calibrationTracker?.close()
        calibrationTracker = HandTracker(this).also { t ->
            t.preferLeftHand = prefs.leftHanded
            t.smoothing = prefs.handSmoothing
            t.targetFps = prefs.camFps
            t.listener = object : HandTracker.Listener {
                override fun onObservation(obs: HandObservation) {
                    overlay.obs = obs
                    overlay.postInvalidate()
                    runOnUiThread {
                        val tv = calibrationStatus ?: return@runOnUiThread
                        if (obs.found) {
                            tv.text = "HAND DETECTED  —  pinch: " + (if (obs.pinchRatio < 0.36f) "YES" else "no") + "  —  " + (if (obs.palmOpen) "open palm" else if (obs.fist) "fist" else "")
                            tv.setTextColor(0xFF35D07F.toInt())
                        } else {
                            tv.text = "NO HAND  —  move your hand in front of the rear camera"
                            tv.setTextColor(0xFFFFC24B.toInt())
                        }
                    }
                }
            }
        }
        preview.tag = preview
        startCalibrationCamera()
    }

    private fun startCalibrationCamera() {
        val tracker = calibrationTracker ?: return
        val preview = calibrationOverlay?.parent?.let { (it as? FrameLayout)?.getChildAt(0) as? PreviewView } ?: return
        val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: 0 else @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation
        tracker.start(this, preview, rotation)
    }

    // ------------------------------------------------------------------ in-app updater

    /** Asks GitHub Releases for the newest APK and opens the update window if it is newer. */
    private fun checkForUpdate(auto: Boolean) {
        if (updateChecking) return
        updateChecking = true
        checkUpdateBtn?.isEnabled = false
        if (!auto) updateStatusView?.text = "Checking for updates…"
        Thread {
            val info = updateManager.fetchLatest()
            runOnUiThread {
                updateChecking = false
                checkUpdateBtn?.isEnabled = true
                when {
                    info == null -> {
                        if (!auto) {
                            updateStatusView?.text = "Could not check for updates. Check the internet connection."
                            Toast.makeText(this, "Could not check for updates", Toast.LENGTH_SHORT).show()
                        }
                    }
                    !UpdateManager.isNewer(info.versionName, BuildConfig.VERSION_NAME) -> {
                        updateStatusView?.text = "Version ${BuildConfig.VERSION_NAME} — up to date"
                        if (!auto) {
                            Toast.makeText(this, "You have the latest version (v${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> {
                        updateStatusView?.text = "Update available: v${info.versionName} (installed v${BuildConfig.VERSION_NAME})"
                        if (!isFinishing) showUpdateDialog(info)
                    }
                }
            }
        }.start()
    }

    private fun showUpdateDialog(info: UpdateInfo) {
        try {
            if (updateDialog?.isShowing == true) updateDialog?.dismiss()
        } catch (_: Exception) {
        }
        val notes = info.notes.trim().let { if (it.length > 1200) it.take(1200) + "…" else it }
        val size = if (info.apkSize > 0) String.format(Locale.US, "\nDownload size: %.1f MB", info.apkSize / 1048576.0) else ""
        val msg = buildString {
            append("A new version of VR Box Player is available.\n\n")
            append("New version: v${info.versionName}\n")
            append("Installed version: v${BuildConfig.VERSION_NAME}$size\n")
            if (notes.isNotEmpty()) {
                append("\nWhat's new:\n")
                append(notes)
                append("\n")
            }
            append("\nTap “Update now”. The app downloads the update and then opens the Android install screen. Tap “Install” there to finish.")
        }
        updateDialog = AlertDialog.Builder(this)
            .setTitle("Update available")
            .setMessage(msg)
            .setPositiveButton("Update now") { _, _ -> startUpdateDownload(info) }
            .setNegativeButton("Later", null)
            .setCancelable(true)
            .show()
    }

    private fun startUpdateDownload(info: UpdateInfo) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val label = textView("Starting download…", 14f, 0xFFA9B6D0.toInt())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(4))
            addView(label)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Downloading update v${info.versionName}")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.show()
        val cancel = AtomicBoolean(false)
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            cancel.set(true)
            dlg.dismiss()
        }
        Thread {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val file = updateManager.downloadApk(info, { p, done, total ->
                runOnUiThread {
                    if (!cancel.get()) {
                        val pct = (p * 100).toInt().coerceIn(0, 100)
                        val secs = ((android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(1)) / 1000f
                        val mbps = done / 1048576f / secs
                        bar.progress = pct
                        val sizeText = if (total > 0) String.format(Locale.US, " (%.0f / %.0f MB)", done / 1048576f, total / 1048576f) else ""
                        label.text = String.format(Locale.US, "Downloaded %d%%%s — %.1f MB/s", pct, sizeText, mbps)
                        if (pct >= 100) label.text = "Download complete. Checking the file…"
                    }
                }
            }, cancel)
            runOnUiThread {
                try {
                    if (dlg.isShowing) dlg.dismiss()
                } catch (_: Exception) {
                }
                if (cancel.get() || isFinishing || isDestroyed) return@runOnUiThread
                if (file == null) {
                    Toast.makeText(this, "Update download failed. Check the internet connection and try again.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                if (canInstallPackages()) {
                    installApk(file)
                } else {
                    pendingUpdateInstall = file
                    Toast.makeText(this, "Allow “VR Box Player” to install unknown apps, then come back to finish the update.", Toast.LENGTH_LONG).show()
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        Toast.makeText(this, "Open Settings → Apps → VR Box Player → Install unknown apps and allow it.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()

    /** Opens the Android installer for the downloaded APK (the user taps Install there). */
    private fun installApk(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open the installer: ${e.message ?: "unknown error"}", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_CALIBRATE = "calibrate"
        const val EXTRA_PICK_BG = "pick_background"
    }
}

/** Draws the tracked hand skeleton and the cursor crosshair on top of the camera preview. */
class CalibrationOverlayView(context: Context) : View(context) {
    @Volatile var obs: HandObservation? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val o = obs ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // The analysis image is 4:3 and PreviewView uses FIT_CENTER.
        val imgAspect = 4f / 3f
        val viewAspect = w / h
        val drawW: Float
        val drawH: Float
        if (viewAspect > imgAspect) {
            drawH = h
            drawW = h * imgAspect
        } else {
            drawW = w
            drawH = w / imgAspect
        }
        val offX = (w - drawW) / 2f
        val offY = (h - drawH) / 2f

        fun px(i: Int): Float = offX + o.landmarks[i * 2] * drawW
        fun py(i: Int): Float = offY + o.landmarks[i * 2 + 1] * drawH

        if (o.found && o.landmarks.size >= 42) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0xFF35D07F.toInt()
            for (c in HandLandmarker.HAND_CONNECTIONS) {
                canvas.drawLine(px(c.start()), py(c.start()), px(c.end()), py(c.end()), paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = 0xFFB8FFD9.toInt()
            for (i in 0 until 21) canvas.drawCircle(px(i), py(i), 4f * density, paint)

            // cursor crosshair at the raw index fingertip
            val cx = offX + o.rawIndexX * drawW
            val cy = offY + o.rawIndexY * drawH
            paint.color = 0xFFFFD54A.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            canvas.drawCircle(cx, cy, 20f * density, paint)
            canvas.drawLine(cx - 30f * density, cy, cx + 30f * density, cy, paint)
            canvas.drawLine(cx, cy - 30f * density, cx, cy + 30f * density, paint)

            if (o.pinchRatio < 0.36f) {
                paint.style = Paint.Style.FILL
                paint.color = 0xFFFF5C7A.toInt()
                canvas.drawCircle(cx, cy - 42f * density, 9f * density, paint)
            }
        }
    }
}
