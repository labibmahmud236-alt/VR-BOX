package com.vrbox.player.vr

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.Image
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.core.content.ContextCompat
import com.vrbox.player.MainActivity
import com.vrbox.player.MouseInput
import com.vrbox.player.VrActivity
import com.vrbox.player.browser.GeckoBrowser
import com.vrbox.player.core.AppPrefs
import com.vrbox.player.core.Bookmark
import com.vrbox.player.core.CUSTOM_BACKGROUND_ID
import com.vrbox.player.core.MAX_WINDOWS
import com.vrbox.player.core.SceneInfo
import com.vrbox.player.core.SceneRepository
import com.vrbox.player.core.SoundFx
import com.vrbox.player.core.VoiceInput
import com.vrbox.player.hand.GestureEngine
import com.vrbox.player.hand.GestureEngine.Swipe
import com.vrbox.player.hand.HandObservation
import com.vrbox.player.hand.HandTracker
import com.vrbox.player.media.FolderSummary
import com.vrbox.player.media.VideoItem
import com.vrbox.player.media.VideoPlayer
import com.vrbox.player.media.VideoRepository
import com.vrbox.player.ui.FilesPage
import com.vrbox.player.ui.Fmt
import com.vrbox.player.ui.HomePage
import com.vrbox.player.ui.Icon
import com.vrbox.player.ui.Icons
import com.vrbox.player.ui.PageHost
import com.vrbox.player.ui.ScenesPage
import com.vrbox.player.ui.SettingsPage
import com.vrbox.player.ui.Theme
import com.vrbox.player.ui.UiCanvas
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The brain of VR mode. It runs on the GL thread (called once per frame from the renderer):
 * gestures -> cursor ray -> hit test -> UI actions -> draw UI bitmaps -> hand them to the renderer.
 */
class VrSession(
    private val activity: VrActivity,
    override val prefs: AppPrefs,
    private val renderer: VrRenderer,
    val headTracker: HeadTracker,
    private val mouse: MouseInput
) : PageHost, GeckoBrowser.Listener, VrRenderer.Delegate {

    enum class Mode { HOME, FILES, PLAYER, BROWSER, SCENES, SETTINGS }

    private enum class OverlayKind { NONE, KEYBOARD, CONFIRM, TABS, EXTENSIONS, BOOKMARKS, HISTORY, INFO, SCREENS }

    private enum class KbTarget { SEARCH, URL, PAGE_TEXT, EXT_URL }

    private class Target(val kind: Kind, val id: String) {
        enum class Kind { OVERLAY, PAGE, BROWSER, PLAYER_CONTENT, NONE }
    }

    // ------------------------------------------------------------------ components
    private val handTracker = HandTracker(activity)
    private val gestures = GestureEngine()
    private val sound = SoundFx()
    private val videoRepo = VideoRepository(activity)
    private val videoPlayer = VideoPlayer(activity, prefs)
    private val browser = GeckoBrowser(activity, prefs)
    private val voice = VoiceInput(activity, { onVoiceResult(it) }, { toast(it) })

    private val scenes: List<SceneInfo> = SceneRepository.load(activity)
    private val overlayCanvas = UiCanvas(1280, 720)

    private val homePage = HomePage(this)
    private val filesPage = FilesPage(this)
    private val scenesPage = ScenesPage(this)
    private val settingsPage = SettingsPage(this)

    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbCache = LruCache<Long, Bitmap>(48)
    private val thumbPending = HashSet<Long>()
    private val sceneThumbs = HashMap<String, Bitmap>()
    private val sceneThumbPending = HashSet<String>()

    @Volatile private var videos: List<VideoItem> = emptyList()
    @Volatile private var folders: List<FolderSummary> = emptyList()

    // ------------------------------------------------------------------ windows

    /** One floating window: its own page mode and its own UI bitmap. */
    private inner class Win(val slot: Int) {
        var mode: Mode = Mode.HOME
        var lastMode: Mode = Mode.FILES
        var drawnMode: Mode? = null
        val canvas = UiCanvas(1280, 720)
        var upload = true
    }

    private val wins = Array(MAX_WINDOWS) { Win(it) }
    private var activeSlot = 0
    private val activeWin: Win get() = wins[activeSlot.coerceIn(0, MAX_WINDOWS - 1)]
    private var overlaySlot = 0
    private var windowCount = prefs.windowCount.coerceIn(1, MAX_WINDOWS)

    private var mode: Mode
        get() = activeWin.mode
        private set(v) {
            activeWin.mode = v
        }
    private var lastMode: Mode
        get() = activeWin.lastMode
        set(v) {
            activeWin.lastMode = v
        }
    private val pageCanvas: UiCanvas get() = activeWin.canvas

    // window placement / layout
    private var layouts: MutableList<WindowLayout> = prefs.windowLayouts().toMutableList()
    private var layoutsDirty = false
    private var lastSizePref = prefs.screenSizeM
    private var lastDistPref = prefs.screenDistanceM
    private var arrangeMode = false
    private var arrangeStartYaw = 0f
    private var arrangeStartY = 0f
    private var arrangeStartSize = 1.8f
    private var arrangeStartDist = 2.6f

    // mouse
    private var lastSeenMouseTs = 0L
    private var lastMouseUse = 0L
    private var lastHandUse = 0L
    private var mouseDownPrev = false

    // ------------------------------------------------------------------ state
    private var overlay: OverlayKind = OverlayKind.NONE
    private var lastHandSeen = 0L
    private var handDetectedNow = false
    private var usingGaze = false
    private var usingMouse = false
    private var gazeDwellFrac = 0f
    private var dwellId: String? = null
    private var dwellStart = 0L
    private var gazeCooldownUntil = 0L

    @Volatile private var overlayDirty = true
    private var pageUpload: Boolean
        get() = activeWin.upload
        set(v) {
            activeWin.upload = v
        }
    private var overlayUpload = true
    private var firstOverlayDraw = true

    @Volatile private var toastMsg = ""
    @Volatile private var toastUntil = 0L
    private var lastOverlayDraw = 0L
    private var lastPeriodicMs = 0L
    private var lastThermalCheck = 0L
    private var thermalReduced = false
    private var thermalNoticeShown = false

    // player OSD
    private var osdVisible = true
    private var osdAutoHideAt = 0L
    private var panelOpen = false
    private var selectedForDelete: VideoItem? = null
    private val videoMatrixTmp = FloatArray(16)

    // browser
    private var browserStarted = false
    private var browserLoadingDrawn = false
    private var chromeForcedUntil = 0L
    private var extFileMode = false
    private var xpiFiles: List<File> = emptyList()

    // keyboard
    private var kbTitle = ""
    private var kbText = ""
    private var kbTarget = KbTarget.SEARCH
    private var kbBangla = false
    private var kbShift = false

    // press / drag state
    private var pressTarget: Target? = null
    private var pressSlot = 0
    private var pressUiX = 0f
    private var pressUiY = 0f
    private var pressU = 0f
    private var pressV = 0f
    private var lastUiX = 0f
    private var lastUiY = 0f
    private var dragging = false
    private var dragStartPending = false
    private var browserTouchActive = false
    private var seekStartPos = 0L
    private var seekStartU = 0f

    // overlay slider geometry (set while drawing)
    private var osdSeekX = 190f
    private var osdSeekW = 760f
    private val panelRects = HashMap<String, FloatArray>()

    // ------------------------------------------------------------------ lifecycle

    fun onResume() {
        val rotation = displayRotation()
        headTracker.setDisplayRotation(rotation)
        headTracker.start(rotation)
        applyHandSettings()
        handTracker.start(activity, null, rotation)
        applyBackground()
        refreshVideos()
        browser.listener = this
        videoPlayer.onChanged = { overlayDirty = true }
        videoPlayer.onError = { e -> toast(e) }
        videoPlayer.onEnded = { overlayDirty = true }
        filesPage.dirty = true
        homePage.dirty = true
        overlayDirty = true
        if (!prefs.cameraNoticeShown) {
            overlay = OverlayKind.INFO
            prefs.cameraNoticeShown = true
        }
    }

    fun onPause() {
        try {
            videoPlayer.pause()
        } catch (_: Exception) {
        }
        handTracker.stop()
        headTracker.stop()
        voice.stop()
    }

    fun onDestroy() {
        try {
            handTracker.close()
        } catch (_: Exception) {
        }
        try {
            videoPlayer.release()
        } catch (_: Exception) {
        }
        try {
            browser.listener = null
            browser.shutdown()
        } catch (_: Exception) {
        }
        try {
            voice.release()
        } catch (_: Exception) {
        }
        sound.release()
        executor.shutdownNow()
    }

    private fun displayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= 30) {
            activity.display?.rotation ?: android.view.Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay.rotation
        }
    }

    private fun applyHandSettings() {
        val fps = if (thermalReduced) min(prefs.camFps, 10) else prefs.camFps
        handTracker.targetFps = fps
        handTracker.preferLeftHand = prefs.leftHanded
        handTracker.smoothing = prefs.handSmoothing
    }

    // ------------------------------------------------------------------ renderer callbacks

    override fun onVideoSurface(st: SurfaceTexture) {
        videoPlayer.attachTexture(st)
    }

    override fun acquireBrowserFrame(): Image? = browser.acquireFrame()

    override fun onGlReady() {
        // Fresh EGL context: everything must be uploaded again.
        for (i in 0 until MAX_WINDOWS) {
            wins[i].upload = true
            wins[i].drawnMode = null
        }
        overlayUpload = true
        homePage.dirty = true
        filesPage.dirty = true
        scenesPage.dirty = true
        settingsPage.dirty = true
        overlayDirty = true
        applyBackground()
    }

    /** Sends the selected background to the renderer: a built-in 360° scene or the user's picture. */
    private fun applyBackground() {
        val id = prefs.sceneId
        if (id == CUSTOM_BACKGROUND_ID) {
            val uri = prefs.customBgUri
            if (!uri.isNullOrBlank()) {
                renderer.setScene(CUSTOM_BACKGROUND_ID, null, uri)
                return
            }
        }
        val sc = scenes.firstOrNull { it.id == id } ?: scenes.firstOrNull()
        if (sc != null) renderer.setScene(sc.id, sc.file, null)
    }

    // ------------------------------------------------------------------ main loop

    override fun onTick(now: Long) {
        // 1. gestures
        val g = gestures.update(handTracker.latest, now)
        handDetectedNow = g.handActive
        if (g.handActive) lastHandSeen = now

        // 1b. mouse state: last input device wins (hand or Bluetooth mouse)
        if (mouse.lastEventMs > lastSeenMouseTs) {
            lastSeenMouseTs = mouse.lastEventMs
            lastMouseUse = now
        }
        val mouseScroll = mouse.consumeScroll()
        if (mouseScroll != 0f) lastMouseUse = now
        val handInput = g.cursorValid && (g.pinchStarted || g.pinchDown || g.pinchEnded ||
            abs(g.cursorDx) + abs(g.cursorDy) > 0.0012f || g.scrollDy != 0f)
        if (handInput) lastHandUse = now
        val useMouse = (mouse.down || now - lastMouseUse < 6000L) && lastMouseUse >= lastHandUse
        usingMouse = useMouse

        // 2. thermal protection (every 2 s)
        if (now - lastThermalCheck > 2000L) {
            lastThermalCheck = now
            checkThermal()
        }

        // 3. dynamic textures that need the GL context (video may run in any window)
        var anyPlayer = false
        for (i in 0 until windowCount) if (wins[i].mode == Mode.PLAYER) anyPlayer = true
        if (anyPlayer) {
            videoPlayer.updateFrame()
            videoPlayer.textureMatrix(videoMatrixTmp)
            renderer.setVideoMatrix(videoMatrixTmp)
            videoPlayer.tick()
            if (osdVisible && osdAutoHideAt > 0L && now > osdAutoHideAt && !panelOpen) {
                osdVisible = false
                osdAutoHideAt = 0L
                overlayDirty = true
            }
        }

        // 4. palm / fist / swipe (hand only) + mouse right button = back
        if (!useMouse) {
            if (g.palmToggle) handlePalm(now)
            if (g.fistToggle) handleRecenterGesture()
            if (g.swipe == Swipe.LEFT) handleSwipeBack()
            if (g.swipe == Swipe.RIGHT) handleSwipeForward()
        }
        if (mouse.consumeRightClick()) handleSwipeBack()

        // 5. cursor ray
        usingGaze = false
        var dir: FloatArray? = null
        if (useMouse) {
            dir = mouseRay(mouse.x, mouse.y)
        } else if (g.cursorValid) {
            dir = handRay(g.cursorX, g.cursorY)
        } else if (prefs.gazeFallback && now - lastHandSeen > 2500) {
            usingGaze = true
            dir = headTracker.forwardWorld()
        }
        val rawHit = if (dir != null) renderer.raycast(0f, 0f, 0f, dir[0], dir[1], dir[2]) else null
        val hit = if (rawHit != null && rawHit.slot < windowCount) rawHit else null
        val uiX = (hit?.u ?: 0f) * 1280f
        val uiY = (hit?.v ?: 0f) * 720f

        // synthetic click edges: mouse left button or hand pinch
        val mouseDownNow = useMouse && mouse.down
        val startEdge = if (useMouse) (mouseDownNow && !mouseDownPrev) else g.pinchStarted
        val downNow = if (useMouse) mouseDownNow else g.pinchDown
        val endEdge = if (useMouse) (!mouseDownNow && mouseDownPrev) else g.pinchEnded
        mouseDownPrev = mouseDownNow

        // the focused window follows the pointer while nothing is pressed
        if (pressTarget == null && hit != null) {
            if (overlay == OverlayKind.NONE) {
                activeSlot = hit.slot.coerceIn(0, windowCount - 1)
            } else if (hit.slot == overlaySlot) {
                activeSlot = overlaySlot
            }
        }
        if (overlay == OverlayKind.NONE) overlaySlot = activeSlot.coerceIn(0, windowCount - 1)

        // 6. pointing + click logic
        if (!usingGaze) {
            if (startEdge && hit != null) {
                if (overlay == OverlayKind.NONE || hit.slot == overlaySlot) {
                    activeSlot = hit.slot.coerceIn(0, windowCount - 1)
                    val t = resolveTarget(hit, uiX, uiY, now)
                    pressTarget = t
                    pressSlot = activeSlot
                    pressUiX = uiX; pressUiY = uiY; pressU = hit.u; pressV = hit.v
                    lastUiX = uiX; lastUiY = uiY
                    dragging = false
                    dragStartPending = false
                    if (t != null && (t.kind == Target.Kind.OVERLAY || t.kind == Target.Kind.PAGE) && isSliderId(t.id)) {
                        dragging = true
                        dragStartPending = true
                    }
                    if (t != null && t.kind == Target.Kind.OVERLAY && (t.id == "ov.win.move" || t.id == "ov.win.resize")) {
                        val l = layouts.getOrElse(activeSlot) { WindowLayout() }
                        arrangeStartYaw = l.yawDeg
                        arrangeStartY = l.yOffsetM
                        arrangeStartSize = l.sizeM
                        arrangeStartDist = l.distanceM
                    }
                    if (t != null && t.kind == Target.Kind.BROWSER) {
                        browser.touchDown(uiX, uiY)
                        browserTouchActive = true
                    }
                    if (t != null && t.kind == Target.Kind.PLAYER_CONTENT) {
                        seekStartPos = videoPlayer.positionMs
                        seekStartU = hit.u
                    }
                }
            } else if (downNow && pressTarget != null && hit != null && hit.slot == pressSlot) {
                activeSlot = pressSlot
                if (!dragging && (abs(uiX - pressUiX) > 12f || abs(uiY - pressUiY) > 12f)) dragging = true
                if (dragging) {
                    dispatchDrag(pressTarget!!, uiX, uiY, lastUiX, lastUiY, hit, now)
                    lastUiX = uiX; lastUiY = uiY
                }
            } else if (endEdge) {
                val t = pressTarget
                if (browserTouchActive) {
                    browser.touchUp(uiX, uiY)
                    browserTouchActive = false
                }
                if (t != null && !dragging) {
                    onClickTarget(t, pressUiX, pressUiY, now)
                }
                persistLayoutsIfNeeded()
                pressTarget = null
                dragging = false
                dragStartPending = false
            } else if (!downNow && pressTarget != null) {
                // pointer lost mid-press
                if (browserTouchActive) {
                    browser.cancelTouch()
                    browserTouchActive = false
                }
                persistLayoutsIfNeeded()
                pressTarget = null
                dragging = false
                dragStartPending = false
            }
            gazeDwellFrac = 0f
            dwellId = null
        } else {
            // gaze cursor: dwell 2 s on a control (needs a hand or mouse to click)
            var id: String? = null
            var target: Target? = null
            var targetSlot = activeSlot
            if (hit != null) {
                activeSlot = hit.slot.coerceIn(0, windowCount - 1)
                val t = resolveTarget(hit, uiX, uiY, now)
                if (t != null && (t.kind == Target.Kind.OVERLAY || t.kind == Target.Kind.PAGE)) {
                    id = t.id
                    target = t
                    targetSlot = activeSlot
                }
            }
            if (id != null && now >= gazeCooldownUntil) {
                if (id != dwellId) {
                    dwellId = id
                    dwellStart = now
                }
                val frac = ((now - dwellStart) / 2000f).coerceIn(0f, 1f)
                gazeDwellFrac = frac
                if (frac >= 1f && target != null) {
                    activeSlot = targetSlot
                    onClickTarget(target, uiX, uiY, now)
                    gazeCooldownUntil = now + 900
                    dwellId = null
                    dwellStart = 0L
                    gazeDwellFrac = 0f
                }
            } else {
                dwellId = null
                gazeDwellFrac = 0f
            }
        }

        // 6b. scrolling: air two-finger scroll (hand) or mouse wheel
        // positive = scroll up (mouse wheel up); fingers moving up scroll down
        val scroll = if (useMouse) mouseScroll * 0.45f else -g.scrollDy
        if (scroll != 0f && pressTarget == null && !usingGaze) {
            val slot = hit?.slot?.coerceIn(0, windowCount - 1) ?: activeSlot.coerceIn(0, windowCount - 1)
            val w = wins[slot]
            when (w.mode) {
                Mode.FILES -> {
                    filesPage.drag(scroll * 650f)
                    overlayDirty = true
                }
                Mode.BROWSER -> browser.scrollBy(0f, -scroll * 1400f)
                Mode.PLAYER -> {
                    if (scroll > 0f) videoPlayer.setVolume(videoPlayer.volume() + 0.05f)
                    else videoPlayer.setVolume(videoPlayer.volume() - 0.05f)
                }
                else -> {}
            }
        }

        // 7. renderer state: pointer sits on the hit point, or in the air along the ray
        val cw: FloatArray = when {
            hit != null -> hit.point
            dir != null -> floatArrayOf(dir[0] * 1.9f, dir[1] * 1.9f, dir[2] * 1.9f)
            else -> floatArrayOf(0f, 0f, -2f)
        }
        val cursorVisible = hit != null || (!usingGaze && (g.cursorValid || useMouse))
        renderer.setCursor(cursorVisible, cw[0], cw[1], cw[2], gazeDwellFrac, downNow)

        // 8. window layouts -> renderer (settings sliders keep controlling window 0)
        syncLayoutsFromPrefs()
        renderer.setWindowLayouts(layouts)

        // 9. content textures + content kind per window
        drawContent(now)
        val overlayOn = if (overlay == OverlayKind.NONE) activeSlot.coerceIn(0, windowCount - 1) else overlaySlot.coerceIn(0, windowCount - 1)
        renderer.setOverlaySlot(overlayOn)
        renderer.setOverlayVisible(true)
        for (slot in 0 until windowCount) {
            val w = wins[slot]
            val kind = when (w.mode) {
                Mode.PLAYER -> when (prefs.videoMode) {
                    1 -> VrRenderer.CONTENT_VIDEO_SBS
                    2 -> VrRenderer.CONTENT_VIDEO_180
                    3 -> VrRenderer.CONTENT_VIDEO_360
                    else -> VrRenderer.CONTENT_VIDEO
                }
                Mode.BROWSER -> if (renderer.hasBrowserFrame()) VrRenderer.CONTENT_BROWSER else VrRenderer.CONTENT_UI
                else -> VrRenderer.CONTENT_UI
            }
            renderer.setContentKind(slot, kind, prefs.videoMode == 1, prefs.videoFlip)
        }

        // 10. overlay
        val periodic = now - lastOverlayDraw > 300L && (anyPlayer || activeWin.mode == Mode.BROWSER || prefs.showFps || now < toastUntil || !handDetectedNow || arrangeMode)
        if (overlayDirty || firstOverlayDraw || periodic) {
            drawOverlay(now)
            overlayDirty = false
            firstOverlayDraw = false
            overlayUpload = true
            lastOverlayDraw = now
        }
        if (overlayUpload) {
            overlayUpload = false
            renderer.uploadOverlayBitmap(overlayCanvas.bitmap)
        }
    }

    private fun persistLayoutsIfNeeded() {
        if (layoutsDirty) {
            layoutsDirty = false
            prefs.setWindowLayouts(layouts)
        }
    }

    /** Keeps the layout of window 0 in sync with the screen size / distance settings sliders. */
    private fun syncLayoutsFromPrefs() {
        val sw = prefs.screenSizeM
        val sd = prefs.screenDistanceM
        if (sw != lastSizePref || sd != lastDistPref) {
            lastSizePref = sw
            lastDistPref = sd
            if (layouts.isNotEmpty()) {
                val l = layouts[0]
                layouts[0] = l.copy(sizeM = sw, distanceM = sd)
                layoutsDirty = true
            }
        }
    }

    private fun updateLayout(slot: Int, l: WindowLayout) {
        if (slot !in layouts.indices) return
        layouts[slot] = l
        layoutsDirty = true
        if (slot == 0) {
            prefs.screenSizeM = l.sizeM
            prefs.screenDistanceM = l.distanceM
            lastSizePref = prefs.screenSizeM
            lastDistPref = prefs.screenDistanceM
        }
    }

    private fun mouseRay(nx: Float, ny: Float): FloatArray {
        val f = headTracker.forwardWorld()
        val r = headTracker.rightWorld()
        val u = headTracker.upWorld()
        val tanH = 0.85f
        val dx = (nx - 0.5f) * 2f * tanH
        val dy = (0.5f - ny) * 2f * tanH * 0.75f
        var vx = f[0] + r[0] * dx + u[0] * dy
        var vy = f[1] + r[1] * dx + u[1] * dy
        var vz = f[2] + r[2] * dx + u[2] * dy
        val len = kotlin.math.sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-5f)
        vx /= len; vy /= len; vz /= len
        return floatArrayOf(vx, vy, vz)
    }

    private fun checkThermal() {
        if (Build.VERSION.SDK_INT < 29) return
        val pm = activity.getSystemService(PowerManager::class.java) ?: return
        val status = pm.currentThermalStatus
        val reduce = status >= PowerManager.THERMAL_STATUS_MODERATE
        if (reduce != thermalReduced) {
            thermalReduced = reduce
            applyHandSettings()
            if (reduce && !thermalNoticeShown) {
                thermalNoticeShown = true
                toast("Phone is warm: hand tracking slowed down to protect frame rate")
            }
        }
    }

    private fun handRay(nx: Float, ny: Float): FloatArray {
        val f = headTracker.forwardWorld()
        val r = headTracker.rightWorld()
        val u = headTracker.upWorld()
        val tanH = 0.6494f * prefs.handRange
        val speed = prefs.handSensitivity
        val dx = (nx - 0.5f) * 2f * tanH * speed
        val dy = (0.5f - ny) * 2f * tanH * 0.75f * speed
        var vx = f[0] + r[0] * dx + u[0] * dy
        var vy = f[1] + r[1] * dx + u[1] * dy
        var vz = f[2] + r[2] * dx + u[2] * dy
        val len = kotlin.math.sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-5f)
        vx /= len; vy /= len; vz /= len
        return floatArrayOf(vx, vy, vz)
    }

    // ------------------------------------------------------------------ gestures

    private fun handlePalm(now: Long) {
        when {
            overlay != OverlayKind.NONE -> {
                closeOverlay()
                sound.toggle()
            }
            mode == Mode.HOME -> {
                restoreLastMode(now)
                toast("Menu hidden")
                sound.toggle()
            }
            else -> {
                goHomeInternal()
                toast("Menu")
                sound.toggle()
            }
        }
    }

    private fun restoreLastMode(now: Long) {
        when (lastMode) {
            Mode.PLAYER -> {
                if (videoPlayer.current != null) {
                    mode = Mode.PLAYER
                    osdVisible = true
                    osdAutoHideAt = now + 6000
                    videoPlayer.resume()
                }
            }
            Mode.BROWSER -> {
                mode = Mode.BROWSER
                startBrowserIfNeeded()
                browser.setForeground(true)
            }
            Mode.FILES -> { mode = Mode.FILES; filesPage.dirty = true }
            Mode.SCENES -> { mode = Mode.SCENES; scenesPage.dirty = true }
            Mode.SETTINGS -> { mode = Mode.SETTINGS; settingsPage.dirty = true }
            else -> {}
        }
        overlayDirty = true
        pageUpload = true
    }

    private fun handleRecenterGesture() {
        headTracker.recenter()
        sound.ok()
        toast("View recentered")
    }

    private fun handleSwipeBack() {
        if (overlay != OverlayKind.NONE) {
            closeOverlay()
            sound.click()
            return
        }
        when (mode) {
            Mode.BROWSER -> {
                browser.goBack()
                sound.click()
            }
            Mode.FILES -> {
                if (!filesPage.back()) goHomeInternal()
                sound.click()
            }
            Mode.PLAYER -> {
                videoPlayer.previous()
                sound.click()
            }
            Mode.SCENES, Mode.SETTINGS -> {
                goHomeInternal()
                sound.click()
            }
            else -> {}
        }
    }

    private fun handleSwipeForward() {
        if (overlay != OverlayKind.NONE) return
        when (mode) {
            Mode.BROWSER -> {
                browser.goForward()
                sound.click()
            }
            Mode.PLAYER -> {
                videoPlayer.next()
                sound.click()
            }
            else -> {}
        }
    }

    // ------------------------------------------------------------------ target resolution / clicks

    private fun chromeVisible(now: Long): Boolean {
        val fs = browser.currentTab()?.fullscreen ?: false
        return !fs || chromeForcedUntil > now
    }

    private fun resolveTarget(hit: ScreenHit, uiX: Float, uiY: Float, now: Long): Target? {
        val slot = hit.slot.coerceIn(0, windowCount - 1)
        val w = wins[slot]
        if (overlay != OverlayKind.NONE) {
            if (slot != overlaySlot) return Target(Target.Kind.NONE, "")
            val ovId = overlayCanvas.hitTest(uiX, uiY)
            return if (ovId != null) Target(Target.Kind.OVERLAY, ovId) else Target(Target.Kind.NONE, "")
        }
        if (arrangeMode) {
            val ovId = overlayCanvas.hitTest(uiX, uiY)
            if (ovId != null && ovId.startsWith("ov.win.")) return Target(Target.Kind.OVERLAY, ovId)
        }
        return when (w.mode) {
            Mode.PLAYER -> {
                val ovId = if (slot == overlaySlot) overlayCanvas.hitTest(uiX, uiY) else null
                if (ovId != null) Target(Target.Kind.OVERLAY, ovId)
                else if (osdVisible || panelOpen) Target(Target.Kind.NONE, "")
                else Target(Target.Kind.PLAYER_CONTENT, "")
            }
            Mode.BROWSER -> {
                if (chromeVisible(now)) {
                    val ovId = if (slot == overlaySlot) overlayCanvas.hitTest(uiX, uiY) else null
                    if (ovId != null) Target(Target.Kind.OVERLAY, ovId) else Target(Target.Kind.BROWSER, "")
                } else {
                    if (uiY < 70f && slot == overlaySlot) Target(Target.Kind.OVERLAY, "ov.br.reveal") else Target(Target.Kind.BROWSER, "")
                }
            }
            else -> {
                val pid = w.canvas.hitTest(uiX, uiY)
                if (pid != null) Target(Target.Kind.PAGE, pid) else Target(Target.Kind.NONE, "")
            }
        }
    }

    private fun isSliderId(id: String): Boolean {
        return id == "set.lens" || id == "set.ipd" || id == "set.size" || id == "set.dist" || id == "set.curve" ||
            id == "set.bright" || id == "set.dim" || id == "set.range" || id == "set.speed" || id == "set.smooth" ||
            id == "scenes.dim" || id == "ov.osd.seek" || id == "ov.pan.size" || id == "ov.pan.dist" || id == "ov.pan.curve"
    }

    private fun dispatchDrag(t: Target, uiX: Float, uiY: Float, lastX: Float, lastY: Float, hit: ScreenHit, now: Long) {
        when (t.kind) {
            Target.Kind.OVERLAY -> {
                when (t.id) {
                    "ov.win.move", "ov.win.resize" -> dragWindowHandle(t.id, hit)
                    else -> overlayDrag(t.id, uiX, uiY)
                }
            }
            Target.Kind.PAGE -> when (mode) {
                Mode.FILES -> filesPage.drag(uiY - lastY)
                Mode.SETTINGS -> if (t.id.startsWith("set.")) settingsPage.drag(t.id, uiX)
                Mode.SCENES -> if (t.id == "scenes.dim") scenesPage.drag(t.id, uiX)
                else -> {}
            }
            Target.Kind.BROWSER -> browser.touchMove(uiX, uiY)
            Target.Kind.PLAYER_CONTENT -> {
                val dur = videoPlayer.durationMs
                if (dur > 0) {
                    val frac = ((hit.u - seekStartU) / 0.9f)
                    val target = (seekStartPos + frac * dur).toLong().coerceIn(0L, dur)
                    if (abs(target - videoPlayer.positionMs) > 250) {
                        videoPlayer.seekTo(target)
                        osdVisible = true
                        osdAutoHideAt = now + 3500
                        overlayDirty = true
                    }
                }
            }
            else -> {}
        }
    }

    private fun onClickTarget(t: Target, uiX: Float, uiY: Float, now: Long) {
        when (t.kind) {
            Target.Kind.OVERLAY -> onOverlayClick(t.id, now)
            Target.Kind.PAGE -> onPageClick(t.id)
            Target.Kind.BROWSER -> {
                if (mode == Mode.BROWSER) {
                    browser.tap(uiX, uiY)
                    sound.click()
                }
            }
            Target.Kind.PLAYER_CONTENT -> {
                osdVisible = true
                osdAutoHideAt = now + 5000
                panelOpen = false
                overlayDirty = true
                sound.click()
            }
            else -> {}
        }
    }

    /** Drags the Move bar (yaw + height) or the Size corner (size + distance) of a window. */
    private fun dragWindowHandle(id: String, hit: ScreenHit) {
        val slot = pressSlot.coerceIn(0, MAX_WINDOWS - 1)
        val l = layouts.getOrElse(slot) { WindowLayout() }
        val du = hit.u - pressU
        val dv = hit.v - pressV
        val updated = if (id == "ov.win.move") {
            l.copy(
                yawDeg = (arrangeStartYaw - du * 62f).coerceIn(-85f, 85f),
                yOffsetM = (arrangeStartY + dv * l.sizeM * 0.5625f).coerceIn(-1.6f, 1.6f)
            )
        } else {
            val f = (1f + du * 2.2f).coerceIn(0.3f, 2.6f)
            l.copy(
                sizeM = (arrangeStartSize * f).coerceIn(0.6f, 4.0f),
                distanceM = (arrangeStartDist * (1f + dv * 1.5f)).coerceIn(0.8f, 6f)
            )
        }
        updateLayout(slot, updated)
    }

    private fun onPageClick(id: String) {
        sound.click()
        // Settings toggles handled in the page; mark overlay for slider readouts.
        when (mode) {
            Mode.HOME -> homePage.onClick(id)
            Mode.FILES -> filesPage.onClick(id)
            Mode.SCENES -> scenesPage.onClick(id)
            Mode.SETTINGS -> settingsPage.onClick(id)
            else -> {}
        }
        overlayDirty = true
    }

    private fun overlayDrag(id: String, x: Float, y: Float) {
        when (id) {
            "ov.osd.seek" -> {
                val dur = videoPlayer.durationMs
                if (dur > 0) {
                    val f = ((x - osdSeekX) / osdSeekW).coerceIn(0f, 1f)
                    videoPlayer.seekTo((f * dur).toLong())
                    if (osdVisible) osdAutoHideAt = SystemClock.uptimeMillis() + 4000
                    overlayDirty = true
                }
            }
            "ov.pan.size", "ov.pan.dist", "ov.pan.curve" -> {
                val r = panelRects[id] ?: return
                val f = ((x - r[0]) / r[1]).coerceIn(0f, 1f)
                when (id) {
                    "ov.pan.size" -> prefs.screenSizeM = 0.8f + f * 3.0f
                    "ov.pan.dist" -> prefs.screenDistanceM = 1.0f + f * 4.5f
                    "ov.pan.curve" -> prefs.screenCurve = f
                }
                overlayDirty = true
            }
        }
    }

    // ------------------------------------------------------------------ overlay clicks

    private fun onOverlayClick(id: String, now: Long) {
        when {
            id == "ov.close" -> {
                closeOverlay()
                sound.click()
            }
            id.startsWith("ov.osd.") -> handleOsdClick(id, now)
            id.startsWith("ov.pan.") -> handlePanelClick(id)
            id == "ov.confirm.yes" -> confirmDelete()
            id == "ov.confirm.no" -> {
                closeOverlay()
                sound.click()
            }
            id == "ov.win.arrangeoff" -> {
                arrangeMode = false
                overlayDirty = true
                sound.click()
            }
            id.startsWith("ov.win.") -> handleWindowClick(id)
            id.startsWith("ov.screens.") -> handleScreensClick(id)
            id.startsWith("ov.br.") -> handleBrowserChromeClick(id, now)
            id.startsWith("ov.tab.") -> handleTabClick(id)
            id.startsWith("ov.ext.") -> handleExtensionClick(id)
            id.startsWith("ov.bmk.") -> handleBookmarkClick(id, history = false)
            id.startsWith("ov.his.") -> handleBookmarkClick(id, history = true)
            id.startsWith("ov.kb.") -> handleKeyboardClick(id)
            id == "ov.info.close" -> {
                closeOverlay()
                sound.click()
            }
        }
    }

    // ------------------------------------------------------------------ multi-screen panel

    private fun handleScreensClick(id: String) {
        sound.click()
        when {
            id == "ov.screens.1" -> setWindowCount(1)
            id == "ov.screens.2" -> setWindowCount(2)
            id == "ov.screens.3" -> setWindowCount(3)
            id == "ov.screens.arrange" -> {
                arrangeMode = !arrangeMode
                overlay = OverlayKind.NONE
                overlayDirty = true
                toast(if (arrangeMode) "Arrange mode: drag the Move bar or the Size corner of a screen" else "Arrange mode off")
            }
            id == "ov.screens.reset" -> {
                layouts = prefs.defaultLayouts().toMutableList()
                prefs.setWindowLayouts(layouts)
                lastSizePref = prefs.screenSizeM
                lastDistPref = prefs.screenDistanceM
                layoutsDirty = false
                overlayDirty = true
                toast("Screen positions reset")
            }
        }
    }

    private fun setWindowCount(n: Int) {
        val c = n.coerceIn(1, MAX_WINDOWS)
        windowCount = c
        prefs.windowCount = c
        val defs = prefs.defaultLayouts()
        val main = WindowLayout(0f, 0f, prefs.screenSizeM, prefs.screenDistanceM)
        // Presets keep the windows side by side without overlapping each other.
        val preset = when (c) {
            1 -> listOf(main, defs[1], defs[2])
            2 -> listOf(
                WindowLayout(0f, 0f, main.sizeM * 0.78f, main.distanceM),
                WindowLayout(30f, 0f, 1.15f, 2.9f),
                defs[2]
            )
            else -> listOf(
                WindowLayout(0f, 0f, main.sizeM * 0.70f, main.distanceM),
                WindowLayout(31f, 0f, 1.0f, 2.8f),
                WindowLayout(-31f, 0f, 1.0f, 2.8f)
            )
        }
        layouts = preset.toMutableList()
        prefs.setWindowLayouts(layouts)
        lastSizePref = prefs.screenSizeM
        lastDistPref = prefs.screenDistanceM
        layoutsDirty = false
        for (i in 0 until MAX_WINDOWS) {
            wins[i].upload = true
            wins[i].drawnMode = null
        }
        if (activeSlot >= c) activeSlot = 0
        overlaySlot = activeSlot
        overlayDirty = true
        sound.ok()
        toast(if (c == 1) "1 screen" else "$c screens: look left and right to see them")
    }

    private fun handleWindowClick(id: String) {
        if (id == "ov.win.close") removeWindow(pressSlot)
    }

    private fun removeWindow(slot: Int) {
        if (slot <= 0 || slot >= windowCount) return
        for (i in slot until windowCount - 1) {
            wins[i].mode = wins[i + 1].mode
            wins[i].lastMode = wins[i + 1].lastMode
            wins[i].drawnMode = null
            wins[i].upload = true
        }
        val last = windowCount - 1
        wins[last].mode = Mode.HOME
        wins[last].lastMode = Mode.FILES
        wins[last].drawnMode = null
        wins[last].upload = true
        windowCount = last
        prefs.windowCount = windowCount
        activeSlot = 0
        overlaySlot = 0
        overlayDirty = true
        sound.click()
        toast("Screen closed")
    }

    private fun drawScreensPanel(ui: UiCanvas) {
        drawScrim(ui)
        ui.panel(220f, 66f, 840f, 590f, 30f)
        ui.text("Multi-screen", 260f, 128f, 34f, Theme.TEXT, true)
        ui.text("Open 1 to 3 floating screens. Turn your head to look around them.", 260f, 160f, 21f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 760f)
        val labels = arrayOf("1 Screen", "2 Screens", "3 Screens")
        for (n in 1..3) {
            val x = 260f + (n - 1) * 190f
            val active = windowCount == n
            ui.button(
                "ov.screens.$n", x, 190f, 170f, 66f, labels[n - 1],
                if (active) Theme.BTN_ACTIVE else Theme.BTN_SECONDARY, 23f,
                if (n == 1) Icon.SCREEN else Icon.TABS
            )
        }
        ui.text("How to arrange", 260f, 306f, 24f, Theme.TEXT, true)
        ui.wrap(
            "Turn on Arrange mode. On each screen, pinch and drag the top Move bar to move it around you, or drag the bottom-right Size corner to make it bigger or smaller. Pinch the X on an extra screen to close it.",
            260f, 340f, 760f, 21f, Theme.TEXT_DIM, false, 4, 29f
        )
        ui.button(
            "ov.screens.arrange", 260f, 456f, 380f, 66f,
            if (arrangeMode) "Arrange mode: ON" else "Arrange mode: OFF",
            if (arrangeMode) Theme.BTN_GOOD else Theme.BTN_PRIMARY, 23f, Icon.TARGET
        )
        ui.button("ov.screens.reset", 656f, 456f, 340f, 66f, "Reset positions", Theme.BTN_SECONDARY, 23f, Icon.RELOAD)
        ui.wrap(
            "Each screen works on its own. For example: Videos on the left screen, the Browser on the right screen. Touch each screen with your hand or mouse.",
            260f, 548f, 620f, 19f, Theme.TEXT_FAINT, false, 2, 26f
        )
        ui.button("ov.close", 860f, 590f, 160f, 56f, "Done", Theme.BTN_PRIMARY, 24f, Icon.CHECK)
    }

    private fun drawArrangeHandles(ui: UiCanvas) {
        // frame around the focused window
        ui.roundRectStroke(4f, 4f, 1272f, 712f, 18f, 0x993D7BFF.toInt(), 5f)
        // Move bar, top centre
        val mx = 460f
        val my = 12f
        val mw = 360f
        val mh = 56f
        ui.roundRect(mx, my, mw, mh, 28f, 0xEE1B2A4A.toInt())
        ui.roundRectStroke(mx + 1f, my + 1f, mw - 2f, mh - 2f, 28f, Theme.ACCENT, 2f)
        ui.text("Move screen", 640f, my + 36f, 22f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.hit("ov.win.move", mx, my, mw, mh)
        // Resize corner, bottom right
        ui.roundRect(1160f, 644f, 104f, 62f, 20f, 0xEE1B2A4A.toInt())
        ui.roundRectStroke(1161f, 645f, 102f, 60f, 20f, Theme.ACCENT, 2f)
        ui.text("Size", 1212f, 682f, 21f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.hit("ov.win.resize", 1150f, 634f, 124f, 82f)
        // Close button for extra windows
        if (activeSlot != 0) {
            ui.circle(1222f, 46f, 30f, 0xEE3A1622.toInt())
            ui.ring(1222f, 46f, 30f, Theme.DANGER, 3f)
            Icons.draw(ui.canvas, Icon.CLOSE, 1222f, 46f, 28f, Theme.TEXT, ui.paintForIcons())
            ui.hit("ov.win.close", 1184f, 8f, 76f, 76f)
        }
        // Finish chip, bottom left
        ui.roundRect(24f, 660f, 230f, 48f, 24f, 0xEE1B2A4A.toInt())
        ui.roundRectStroke(25f, 661f, 228f, 46f, 24f, Theme.STROKE, 2f)
        ui.text("Finish layout", 139f, 691f, 20f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.hit("ov.win.arrangeoff", 24f, 660f, 230f, 48f)
    }

    private fun handleOsdClick(id: String, now: Long) {
        sound.click()
        osdAutoHideAt = now + 6000
        overlayDirty = true
        when (id) {
            "ov.osd.back" -> {
                videoPlayer.pause()
                overlay = OverlayKind.NONE
                panelOpen = false
                mode = Mode.FILES
                filesPage.dirty = true
                pageUpload = true
            }
            "ov.osd.screen" -> panelOpen = !panelOpen
            "ov.osd.prev" -> videoPlayer.previous()
            "ov.osd.rew" -> videoPlayer.seekBy(-10_000)
            "ov.osd.play" -> videoPlayer.togglePlay()
            "ov.osd.fwd" -> videoPlayer.seekBy(10_000)
            "ov.osd.next" -> videoPlayer.next()
            "ov.osd.cc" -> {
                if (videoPlayer.hasSubtitles()) {
                    videoPlayer.enableSubtitles(!videoPlayer.subtitleEnabled)
                    toast(if (videoPlayer.subtitleEnabled) "Subtitles on" else "Subtitles off")
                } else {
                    // Look again in case the user copied an .srt next to the video just now.
                    toast("No subtitles found. Put NAME.srt next to the video (same base name).")
                }
            }
            "ov.osd.mode" -> {
                prefs.videoMode = (prefs.videoMode + 1) % 4
                toast("Video mode: " + videoModeName())
            }
            "ov.osd.voldn" -> videoPlayer.setVolume(videoPlayer.volume() - 0.1f)
            "ov.osd.volup" -> videoPlayer.setVolume(videoPlayer.volume() + 0.1f)
            "ov.osd.delete" -> {
                selectedForDelete = videoPlayer.current
                if (selectedForDelete != null) overlay = OverlayKind.CONFIRM
            }
        }
    }

    private fun handlePanelClick(id: String) {
        sound.click()
        when (id) {
            "ov.pan.close" -> panelOpen = false
            "ov.pan.flip" -> prefs.videoFlip = !prefs.videoFlip
        }
        overlayDirty = true
    }

    private fun videoModeName(): String = when (prefs.videoMode) {
        1 -> "3D side-by-side"
        2 -> "180°"
        3 -> "360°"
        else -> "2D"
    }

    private fun confirmDelete() {
        val item = selectedForDelete ?: return
        sound.warn()
        closeOverlay()
        executor.execute {
            val err = videoRepo.delete(item)
            mainHandler.post {
                if (err == null) {
                    toast("Deleted “${item.title}”")
                    try {
                        videoPlayer.pause()
                    } catch (_: Exception) {
                    }
                    mode = Mode.FILES
                    filesPage.back()
                    refreshVideos()
                } else {
                    toast(err)
                }
                overlayDirty = true
            }
        }
    }

    private fun handleBrowserChromeClick(id: String, now: Long) {
        sound.click()
        overlayDirty = true
        when (id) {
            "ov.br.reveal" -> {
                chromeForcedUntil = now + 6000
                return
            }
            "ov.br.tabs" -> overlay = OverlayKind.TABS
            "ov.br.back" -> browser.goBack()
            "ov.br.fwd" -> browser.goForward()
            "ov.br.reload" -> browser.reload()
            "ov.br.addr" -> showKeyboard("Address", browser.currentTab()?.url ?: "", KbTarget.URL)
            "ov.br.star" -> toggleBookmark()
            "ov.br.bookmarks" -> overlay = OverlayKind.BOOKMARKS
            "ov.br.history" -> overlay = OverlayKind.HISTORY
            "ov.br.ext" -> {
                extFileMode = false
                browser.refreshExtensions()
                overlay = OverlayKind.EXTENSIONS
            }
            "ov.br.kb" -> showKeyboard("Type text for the page", "", KbTarget.PAGE_TEXT)
            "ov.br.home" -> goHomeInternal()
        }
    }

    private fun toggleBookmark() {
        val tab = browser.currentTab() ?: return
        val url = tab.url
        if (url.isBlank()) {
            toast("Nothing to bookmark")
            return
        }
        val list = prefs.bookmarks.toMutableList()
        val existing = list.indexOfFirst { it.url == url }
        if (existing >= 0) {
            list.removeAt(existing)
            prefs.bookmarks = list
            toast("Bookmark removed")
        } else {
            list.add(0, Bookmark(tab.title.ifBlank { url }, url))
            prefs.bookmarks = list
            toast("Bookmarked: ${tab.title.ifBlank { url }}")
        }
        overlayDirty = true
    }

    private fun handleTabClick(id: String) {
        sound.click()
        when {
            id == "ov.tab.new" -> {
                browser.newTab(null)
                closeOverlay()
            }
            id.startsWith("ov.tab.sel:") -> {
                val i = id.removePrefix("ov.tab.sel:").toIntOrNull() ?: return
                browser.selectTab(i)
                closeOverlay()
            }
            id.startsWith("ov.tab.close:") -> {
                val i = id.removePrefix("ov.tab.close:").toIntOrNull() ?: return
                browser.closeTab(i)
                overlayDirty = true
            }
        }
    }

    private fun handleExtensionClick(id: String) {
        sound.click()
        overlayDirty = true
        val exts = browser.extensionsList
        when {
            id == "ov.ext.refresh" -> browser.refreshExtensions()
            id == "ov.ext.install_url" -> showKeyboard("Extension .xpi URL (https://…)", "", KbTarget.EXT_URL)
            id == "ov.ext.install_file" -> {
                xpiFiles = browser.findXpiFiles()
                extFileMode = true
                if (xpiFiles.isEmpty()) toast("No .xpi files found in the Download folder")
            }
            id == "ov.ext.back" -> extFileMode = false
            id.startsWith("ov.ext.file:") -> {
                val i = id.removePrefix("ov.ext.file:").toIntOrNull() ?: return
                val f = xpiFiles.getOrNull(i) ?: return
                browser.installFromFile(f.absolutePath)
                extFileMode = false
                toast("Installing ${f.name}…")
            }
            id.startsWith("ov.ext.toggle:") -> {
                val i = id.removePrefix("ov.ext.toggle:").toIntOrNull() ?: return
                val ext = exts.getOrNull(i) ?: return
                browser.setExtensionEnabled(ext, !ext.metaData.enabled)
            }
            id.startsWith("ov.ext.remove:") -> {
                val i = id.removePrefix("ov.ext.remove:").toIntOrNull() ?: return
                val ext = exts.getOrNull(i) ?: return
                browser.uninstallExtension(ext)
            }
        }
    }

    private fun handleBookmarkClick(id: String, history: Boolean) {
        sound.click()
        overlayDirty = true
        val list = if (history) prefs.history else prefs.bookmarks
        when {
            id.startsWith("ov.bmk.open:") || id.startsWith("ov.his.open:") -> {
                val i = id.substringAfter(':').toIntOrNull() ?: return
                val b = list.getOrNull(i) ?: return
                closeOverlay()
                browser.loadUrl(b.url)
            }
            id.startsWith("ov.bmk.del:") || id.startsWith("ov.his.del:") -> {
                val i = id.substringAfter(':').toIntOrNull() ?: return
                val m = list.toMutableList()
                if (i in m.indices) {
                    m.removeAt(i)
                    if (history) prefs.history = m else prefs.bookmarks = m
                }
            }
            id == "ov.bmk.add" -> toggleBookmark()
            id == "ov.his.clear" -> {
                prefs.history = emptyList()
                toast("History cleared")
            }
        }
    }

    private fun handleKeyboardClick(id: String) {
        when {
            id == "ov.kb.lang" -> {
                kbBangla = !kbBangla
                sound.click()
                overlayDirty = true
            }
            id == "ov.kb.shift" -> {
                kbShift = !kbShift
                sound.click()
                overlayDirty = true
            }
            id == "ov.kb.back" -> {
                if (kbText.isNotEmpty()) kbText = kbText.dropLast(1)
                sound.click()
                overlayDirty = true
            }
            id == "ov.kb.space" -> {
                kbText = appendLimited(kbText, " ")
                sound.click()
                overlayDirty = true
            }
            id == "ov.kb.voice" -> {
                sound.click()
                voice.start(if (kbBangla) "bn-BD" else "en-US")
                toast("Listening… speak now")
            }
            id == "ov.kb.cancel" -> {
                sound.click()
                closeOverlay()
            }
            id == "ov.kb.done" -> {
                sound.ok()
                val text = kbText.trim()
                closeOverlay()
                when (kbTarget) {
                    KbTarget.SEARCH -> filesPage.applyQuery(text)
                    KbTarget.URL -> browser.loadUrl(normalizeUrl(text))
                    KbTarget.EXT_URL -> {
                        browser.installFromUrl(normalizeUrl(text))
                        overlay = OverlayKind.EXTENSIONS
                    }
                    KbTarget.PAGE_TEXT -> {
                        browser.typeText(text)
                    }
                }
            }
            id.startsWith("ov.kb.key:") -> {
                var ch = id.removePrefix("ov.kb.key:")
                if (!kbBangla && kbShift && ch.length == 1 && ch[0] in 'a'..'z') {
                    ch = ch.uppercase(Locale.US)
                    kbShift = false
                }
                kbText = appendLimited(kbText, ch)
                sound.click()
                overlayDirty = true
            }
            id == "ov.kb.field" -> {}
        }
    }

    private fun appendLimited(base: String, add: String): String {
        val s = base + add
        return if (s.length > 400) s.takeLast(400) else s
    }

    private fun onVoiceResult(text: String) {
        val sep = if (kbText.isNotEmpty() && !kbText.endsWith(" ")) " " else ""
        kbText = appendLimited(kbText, sep + text)
        overlayDirty = true
        toast("Voice: $text")
    }

    private fun showKeyboard(title: String, initial: String, target: KbTarget) {
        kbTitle = title
        kbText = initial
        kbTarget = target
        kbShift = false
        overlay = OverlayKind.KEYBOARD
        overlayDirty = true
    }

    private fun closeOverlay() {
        overlay = OverlayKind.NONE
        selectedForDelete = null
        extFileMode = false
        overlayDirty = true
    }

    private fun normalizeUrl(input: String): String {
        val s = input.trim()
        if (s.isEmpty()) return "about:blank"
        val lower = s.lowercase(Locale.US)
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("about:") || lower.startsWith("file:") || lower.startsWith("data:")) return s
        val looksLikeHost = !s.contains(' ') && (s.contains('.') || lower.startsWith("localhost"))
        return if (looksLikeHost) "https://$s"
        else "https://www.google.com/search?q=" + URLEncoder.encode(s, "UTF-8")
    }

    // ------------------------------------------------------------------ PageHost

    override fun goHome() {
        goHomeInternal()
    }

    private fun goHomeInternal() {
        if (mode == Mode.PLAYER) {
            videoPlayer.pause()
            panelOpen = false
        }
        if (mode == Mode.BROWSER) {
            browser.setForeground(false)
        }
        if (mode != Mode.HOME) lastMode = mode
        mode = Mode.HOME
        closeOverlay()
        homePage.dirty = true
        pageUpload = true
        overlayDirty = true
    }

    override fun goFiles() {
        refreshVideos()
        filesPage.dirty = true
        if (mode == Mode.PLAYER) videoPlayer.pause()
        if (mode == Mode.BROWSER) browser.setForeground(false)
        if (mode != Mode.FILES) lastMode = mode
        mode = Mode.FILES
        pageUpload = true
        overlayDirty = true
    }

    override fun goScenes() {
        if (mode == Mode.PLAYER) videoPlayer.pause()
        if (mode == Mode.BROWSER) browser.setForeground(false)
        if (mode != Mode.SCENES) lastMode = mode
        mode = Mode.SCENES
        scenesPage.dirty = true
        pageUpload = true
        overlayDirty = true
    }

    override fun goSettings() {
        if (mode == Mode.PLAYER) videoPlayer.pause()
        if (mode == Mode.BROWSER) browser.setForeground(false)
        if (mode != Mode.SETTINGS) lastMode = mode
        mode = Mode.SETTINGS
        settingsPage.dirty = true
        pageUpload = true
        overlayDirty = true
    }

    override fun goBrowser(url: String) {
        startBrowserIfNeeded()
        if (mode == Mode.PLAYER) videoPlayer.pause()
        if (mode != Mode.BROWSER) lastMode = mode
        mode = Mode.BROWSER
        closeOverlay()
        pageUpload = true
        overlayDirty = true
        browser.setForeground(true)
        if (browser.tabs.isEmpty()) {
            browser.newTab(url)
        } else {
            browser.selectTab(browser.current)
            browser.loadUrl(url)
        }
    }

    override fun goYouTube() {
        goBrowser(GeckoBrowser.YOUTUBE_URL)
    }

    private fun startBrowserIfNeeded() {
        if (browserStarted) return
        browserStarted = true
        browser.listener = this
        browser.start()
        browser.setForeground(true)
    }

    override fun goPlayer(item: VideoItem) {
        closeOverlay()
        val list = videos.filter { it.folder == item.folder }.sortedBy { it.title.lowercase(Locale.US) }
            .ifEmpty { listOf(item) }
        val idx = list.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        videoPlayer.play(list, idx)
        lastMode = Mode.PLAYER
        mode = Mode.PLAYER
        osdVisible = true
        osdAutoHideAt = SystemClock.uptimeMillis() + 6000
        panelOpen = false
        overlayDirty = true
        sound.ok()
    }

    override fun openCalibration() {
        val intent = Intent(activity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_CALIBRATE, true)
        }
        activity.startActivity(intent)
        activity.finish()
    }

    override fun exitVr() {
        activity.finish()
    }

    override fun recenter() {
        handleRecenterGesture()
    }

    override fun allVideos(): List<VideoItem> = videos

    override fun allFolders(): List<FolderSummary> = folders

    override fun refreshVideos() {
        executor.execute {
            try {
                val list = videoRepo.loadVideos()
                videos = list
                folders = videoRepo.summarize(list)
            } catch (e: Exception) {
                Log.w(TAG, "video scan failed", e)
            }
            mainHandler.post {
                filesPage.dirty = true
                overlayDirty = true
            }
        }
    }

    override fun videoThumb(item: VideoItem): Bitmap? {
        val cached = thumbCache.get(item.id)
        if (cached != null) return cached
        synchronized(thumbPending) {
            if (!thumbPending.add(item.id)) return null
        }
        executor.execute {
            val bmp = try {
                videoRepo.loadThumbnail(item)
            } catch (_: Exception) {
                null
            }
            synchronized(thumbPending) { thumbPending.remove(item.id) }
            if (bmp != null) {
                thumbCache.put(item.id, bmp)
                mainHandler.post { filesPage.dirty = true }
            }
        }
        return null
    }

    override fun requestSearch(current: String) {
        showKeyboard("Search videos", current, KbTarget.SEARCH)
    }

    override fun scenes(): List<SceneInfo> = scenes

    override fun sceneThumb(scene: SceneInfo): Bitmap? {
        synchronized(sceneThumbs) {
            sceneThumbs[scene.id]?.let { return it }
            if (!sceneThumbPending.add(scene.id)) return null
        }
        executor.execute {
            var bmp: Bitmap? = null
            try {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = 8
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                bmp = activity.assets.open(scene.file).use { BitmapFactory.decodeStream(it, null, opts) }
            } catch (_: Exception) {
            }
            synchronized(sceneThumbs) {
                sceneThumbPending.remove(scene.id)
                if (bmp != null) sceneThumbs[scene.id] = bmp
            }
            mainHandler.post { scenesPage.dirty = true }
        }
        return null
    }

    override fun selectScene(id: String) {
        if (id == CUSTOM_BACKGROUND_ID) {
            if (prefs.customBgUri.isNullOrBlank()) {
                pickBackgroundPicture()
                return
            }
            prefs.sceneId = id
            applyBackground()
            scenesPage.dirty = true
            sound.ok()
            toast("Background: My picture")
            return
        }
        val sc = scenes.firstOrNull { it.id == id } ?: return
        prefs.sceneId = id
        applyBackground()
        scenesPage.dirty = true
        sound.ok()
        toast("Scene: ${sc.title}")
    }

    override fun currentSceneId(): String = prefs.sceneId

    override fun openScreens() {
        overlaySlot = activeSlot
        overlay = OverlayKind.SCREENS
        overlayDirty = true
        sound.click()
    }

    override fun pickBackgroundPicture() {
        val intent = Intent(activity, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_PICK_BG, true)
        }
        activity.startActivity(intent)
        activity.finish()
    }

    override fun hasCustomBackground(): Boolean = !prefs.customBgUri.isNullOrBlank()

    override fun customBgThumb(): Bitmap? {
        val uriText = prefs.customBgUri ?: return null
        synchronized(sceneThumbs) {
            sceneThumbs[CUSTOM_BACKGROUND_ID]?.let { return it }
            if (!sceneThumbPending.add(CUSTOM_BACKGROUND_ID)) return null
        }
        executor.execute {
            var bmp: Bitmap? = null
            try {
                val uri = android.net.Uri.parse(uriText)
                val resolver = activity.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    var sample = 1
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    while (maxDim / sample > 480) sample *= 2
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                }
            } catch (_: Exception) {
            }
            synchronized(sceneThumbs) {
                sceneThumbPending.remove(CUSTOM_BACKGROUND_ID)
                if (bmp != null) sceneThumbs[CUSTOM_BACKGROUND_ID] = bmp
            }
            mainHandler.post { scenesPage.dirty = true }
        }
        return null
    }

    override fun settingsChanged(handChanged: Boolean) {
        if (handChanged) applyHandSettings()
        overlayDirty = true
        settingsPage.dirty = true
    }

    override fun isVrReady(): Boolean = headTracker.sensorAvailable

    override fun statusLine(): String {
        return when {
            usingMouse -> "Mouse control active"
            SystemClock.uptimeMillis() - lastHandSeen < 1200 -> "Hand tracking ready"
            else -> "Show your hand to the camera, or use a mouse"
        }
    }

    override fun fpsText(): String = String.format(Locale.US, "%.0f fps • hand %.0f fps", renderer.renderFps, handTracker.trackingFps)

    // ------------------------------------------------------------------ callbacks from other threads

    override fun onBrowserChanged() {
        overlayDirty = true
    }

    override fun onExtensionsChanged() {
        overlayDirty = true
    }

    override fun onStatus(message: String) {
        toast(message)
    }

    private fun toast(msg: String) {
        toastMsg = msg
        toastUntil = SystemClock.uptimeMillis() + 3400L
        overlayDirty = true
    }

    // ------------------------------------------------------------------ content drawing

    private fun drawContent(now: Long) {
        val dirtyHome = homePage.dirty
        val dirtyFiles = filesPage.dirty
        val dirtyScenes = scenesPage.dirty
        val dirtySettings = settingsPage.dirty
        for (slot in 0 until windowCount) {
            val w = wins[slot]
            var redraw = false
            when (w.mode) {
                Mode.HOME -> if (dirtyHome || w.drawnMode != w.mode) { homePage.draw(w.canvas); redraw = true }
                Mode.FILES -> if (dirtyFiles || w.drawnMode != w.mode) { filesPage.draw(w.canvas); redraw = true }
                Mode.SCENES -> if (dirtyScenes || w.drawnMode != w.mode) { scenesPage.draw(w.canvas); redraw = true }
                Mode.SETTINGS -> if (dirtySettings || w.drawnMode != w.mode) { settingsPage.draw(w.canvas); redraw = true }
                Mode.BROWSER -> {
                    if (!renderer.hasBrowserFrame()) {
                        if (!browserLoadingDrawn || w.drawnMode != w.mode) {
                            drawBrowserLoading(w.canvas)
                            redraw = true
                            browserLoadingDrawn = true
                        }
                    } else {
                        browserLoadingDrawn = false
                    }
                }
                Mode.PLAYER -> {}
            }
            if (redraw) {
                w.drawnMode = w.mode
                w.upload = true
            }
            if (w.upload) {
                w.upload = false
                renderer.uploadContentBitmap(slot, w.canvas.bitmap)
            }
        }
    }

    private fun drawBrowserLoading(ui: UiCanvas) {
        ui.begin()
        ui.backgroundGradient(0xFF0B1020.toInt(), 0xFF16203A.toInt())
        ui.text("Starting Firefox engine…", 640f, 340f, 40f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.text("GeckoView is loading. The page appears in a moment.", 640f, 390f, 24f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.CENTER)
    }

    // ------------------------------------------------------------------ overlay drawing

    private fun drawOverlay(now: Long) {
        val ui = overlayCanvas
        ui.begin(null)

        when (mode) {
            Mode.BROWSER -> {
                if (overlay == OverlayKind.NONE && chromeVisible(now)) drawBrowserChrome(ui)
                if (overlay == OverlayKind.NONE && !chromeVisible(now)) drawRevealChip(ui)
            }
            Mode.PLAYER -> drawPlayerOsd(ui, now)
            else -> {}
        }

        when (overlay) {
            OverlayKind.KEYBOARD -> drawKeyboard(ui)
            OverlayKind.CONFIRM -> drawConfirm(ui)
            OverlayKind.TABS -> drawTabsList(ui)
            OverlayKind.EXTENSIONS -> drawExtensions(ui)
            OverlayKind.BOOKMARKS -> drawBookmarkList(ui, prefs.bookmarks, "Bookmarks", history = false)
            OverlayKind.HISTORY -> drawBookmarkList(ui, prefs.history, "History", history = true)
            OverlayKind.INFO -> drawInfo(ui)
            OverlayKind.SCREENS -> drawScreensPanel(ui)
            OverlayKind.NONE -> {}
        }

        if (arrangeMode && overlay == OverlayKind.NONE) drawArrangeHandles(ui)
        drawStatus(ui, now)
    }

    private fun drawStatus(ui: UiCanvas, now: Long) {
        // toast
        if (now < toastUntil && toastMsg.isNotEmpty()) {
            val tw = min(1100f, ui.measure(toastMsg, 24f, true) + 56f)
            val x = (1280f - tw) / 2f
            ui.roundRect(x, 106f, tw, 54f, 27f, 0xEE1B2A4A.toInt())
            ui.roundRectStroke(x + 1f, 107f, tw - 2f, 52f, 27f, 0x884F8CFF.toInt(), 2f)
            ui.text(toastMsg, 640f, 141f, 24f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER, tw - 40f)
        }
        // hand status chip
        val noHand = !handDetectedNow && now - lastHandSeen > 1500
        if (noHand && overlay != OverlayKind.KEYBOARD) {
            val gazeOn = prefs.gazeFallback
            val label = if (gazeOn) "HAND NOT DETECTED  •  Show your hand to the camera, or use a mouse  •  Gaze: look at a button for 2 s"
            else "HAND NOT DETECTED  •  Show your hand in front of the rear camera opening, or connect a mouse"
            val tw = ui.measure(label, 21f, true) + 70f
            val x = (1280f - tw) / 2f
            ui.roundRect(x, 660f, tw, 46f, 23f, 0xDD3A2A10.toInt())
            ui.roundRectStroke(x + 1f, 661f, tw - 2f, 44f, 23f, Theme.WARN, 2f)
            ui.circle(x + 30f, 683f, 8f, Theme.WARN)
            ui.text(label, x + 50f, 691f, 21f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, tw - 66f)
        }
        // fps / debug chip
        if (prefs.showFps) {
            val label = fpsText() + if (usingGaze) " • gaze" else if (handDetectedNow) " • hand" else " • no hand"
            val tw = ui.measure(label, 18f, true) + 30f
            ui.roundRect(14f, 676f, tw, 32f, 16f, 0xAA0B1020.toInt())
            ui.text(label, 14f + 15f, 698f, 18f, if (handDetectedNow) Theme.GOOD else Theme.TEXT_DIM, true, com.vrbox.player.ui.Align.LEFT, tw - 24f)
        }
        // scene name chip in home
        if (mode == Mode.HOME && overlay == OverlayKind.NONE) {
            val sc = if (prefs.sceneId == CUSTOM_BACKGROUND_ID) "My picture"
            else scenes.firstOrNull { it.id == prefs.sceneId }?.title ?: ""
            if (sc.isNotEmpty()) {
                val label = "Scene: $sc"
                val tw = ui.measure(label, 18f, true) + 30f
                ui.roundRect(1266f - tw, 676f, tw, 32f, 16f, 0xAA0B1020.toInt())
                ui.text(label, 1266f - tw + 15f, 698f, 18f, Theme.TEXT_DIM, true)
            }
        }
    }

    private fun drawPlayerOsd(ui: UiCanvas, now: Long) {
        val item = videoPlayer.current
        ui.begin(null)

        // subtitles
        val cue = videoPlayer.currentCueText()
        if (cue.isNotEmpty()) {
            ui.roundRect(170f, 440f, 940f, 96f, 18f, 0xB00B1020.toInt())
            ui.wrap(cue, 200f, 480f, 880f, 28f, Theme.TEXT, true, 2, 34f)
        }

        if (!osdVisible) return

        // top bar
        ui.roundRect(0f, 0f, 1280f, 96f, 0f, 0xD00C1222.toInt())
        ui.iconButton("ov.osd.back", 24f, 14f, 72f, 68f, Icon.BACK)
        ui.text(item?.title ?: "Video", 112f, 50f, 28f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 560f)
        ui.text(item?.folder ?: "", 112f, 78f, 19f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 560f)
        val modeLabel = videoModeName()
        val mw = ui.measure(modeLabel, 20f, true) + 34f
        ui.roundRect(690f, 26f, mw, 42f, 21f, 0xFF243152.toInt())
        ui.text(modeLabel, 690f + mw / 2f, 54f, 20f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.iconButton("ov.osd.screen", 1060f, 14f, 100f, 68f, Icon.SCREEN, "Screen", active = panelOpen)
        ui.iconButton("ov.osd.delete", 1172f, 14f, 84f, 68f, Icon.TRASH, "Delete", color = 0xFFFF9AA0.toInt())

        // bottom bar
        ui.roundRect(0f, 556f, 1280f, 164f, 0f, 0xD00C1222.toInt())
        val dur = videoPlayer.durationMs
        val pos = videoPlayer.positionMs
        val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
        osdSeekX = 190f
        osdSeekW = 760f
        ui.slider("ov.osd.seek", osdSeekX, 560f, osdSeekW, frac, "", "")
        ui.text(Fmt.duration(pos), 116f, 604f, 23f, Theme.TEXT, true, com.vrbox.player.ui.Align.RIGHT)
        ui.text(Fmt.duration(dur), 960f, 604f, 23f, Theme.TEXT_DIM, false)
        ui.text("Vol ${(videoPlayer.volume() * 100).roundToInt()}%", 1244f, 604f, 21f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.RIGHT)

        val y = 636f
        val h = 66f
        ui.iconButton("ov.osd.prev", 32f, y, 72f, h, Icon.PREV)
        ui.iconButton("ov.osd.rew", 112f, y, 72f, h, Icon.REWIND)
        ui.button("ov.osd.play", 192f, y, 110f, h, "", Theme.BTN_PRIMARY, icon = if (videoPlayer.isPlaying) Icon.PAUSE else Icon.PLAY)
        ui.iconButton("ov.osd.fwd", 310f, y, 72f, h, Icon.FORWARD10)
        ui.iconButton("ov.osd.next", 390f, y, 72f, h, Icon.NEXT)
        ui.iconButton(
            "ov.osd.cc", 470f, y, 84f, h,
            if (videoPlayer.subtitleEnabled && videoPlayer.hasSubtitles()) Icon.CC_ON else Icon.CC,
            "CC",
            active = videoPlayer.subtitleEnabled && videoPlayer.hasSubtitles()
        )
        ui.button("ov.osd.mode", 562f, y, 180f, h, "Mode: $modeLabel", Theme.BTN_SECONDARY, 21f)
        ui.iconButton("ov.osd.voldn", 750f, y, 72f, h, Icon.VOLUME_DOWN)
        ui.iconButton("ov.osd.volup", 830f, y, 72f, h, Icon.VOLUME_UP)

        // screen panel
        if (panelOpen) {
            ui.roundRect(330f, 140f, 620f, 400f, 28f, 0xF21A2238.toInt())
            ui.roundRectStroke(331f, 141f, 618f, 398f, 28f, Theme.STROKE, 2f)
            ui.text("Screen", 370f, 190f, 30f, Theme.TEXT, true)
            val baseX = 370f
            val w = 540f
            panelRects.clear()
            panelRects["ov.pan.size"] = floatArrayOf(baseX, w)
            panelRects["ov.pan.dist"] = floatArrayOf(baseX, w)
            panelRects["ov.pan.curve"] = floatArrayOf(baseX, w)
            ui.slider("ov.pan.size", baseX, 210f, w, ((prefs.screenSizeM - 0.8f) / 3.0f).coerceIn(0f, 1f), "Screen size", String.format(Locale.US, "%.1f m", prefs.screenSizeM))
            ui.slider("ov.pan.dist", baseX, 274f, w, ((prefs.screenDistanceM - 1.0f) / 4.5f).coerceIn(0f, 1f), "Distance", String.format(Locale.US, "%.1f m", prefs.screenDistanceM))
            ui.slider("ov.pan.curve", baseX, 338f, w, prefs.screenCurve, "Curve", "${(prefs.screenCurve * 100).roundToInt()}%")
            ui.roundRect(baseX, 410f, w, 54f, 16f, 0x66131A2E)
            ui.text("Flip video vertically", baseX + 18f, 444f, 23f, Theme.TEXT, true)
            ui.toggle("ov.pan.flip", baseX, 410f, w, 54f, prefs.videoFlip)
            ui.button("ov.pan.close", baseX, 474f, w, 52f, "Done", Theme.BTN_PRIMARY, 24f, Icon.CHECK)
        }
    }

    private fun drawRevealChip(ui: UiCanvas) {
        ui.roundRect(1080f, 12f, 176f, 48f, 24f, 0xCC0C1222.toInt())
        ui.roundRectStroke(1081f, 13f, 174f, 46f, 24f, Theme.STROKE, 2f)
        ui.text("Show toolbar", 1168f, 43f, 21f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.hit("ov.br.reveal", 1080f, 12f, 176f, 48f)
    }

    private fun drawBrowserChrome(ui: UiCanvas) {
        val tab = browser.currentTab()
        ui.roundRect(0f, 0f, 1280f, 92f, 0f, 0xEA0C1222.toInt())

        val bw = 64f
        val bh = 68f
        val y = 12f
        // tabs with a count badge
        ui.iconButton("ov.br.tabs", 14f, y, bw, bh, Icon.TABS)
        val count = browser.tabs.size.coerceAtLeast(1)
        ui.circle(14f + bw - 12f, y + 12f, 13f, Theme.ACCENT)
        ui.text(count.toString(), 14f + bw - 12f, y + 17f, 16f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
        ui.iconButton("ov.br.back", 86f, y, bw, bh, Icon.BACK, enabled = tab?.canGoBack == true, color = if (tab?.canGoBack == true) Theme.TEXT else Theme.TEXT_FAINT)
        ui.iconButton("ov.br.fwd", 158f, y, bw, bh, Icon.FORWARD, enabled = tab?.canGoForward == true, color = if (tab?.canGoForward == true) Theme.TEXT else Theme.TEXT_FAINT)
        ui.iconButton("ov.br.reload", 230f, y, bw, bh, if (tab?.loading == true) Icon.CLOSE else Icon.RELOAD)

        // address field
        ui.roundRect(304f, 14f, 478f, 64f, 20f, 0xFF1A2238.toInt())
        ui.roundRectStroke(305f, 15f, 476f, 62f, 20f, Theme.STROKE, 1.5f)
        Icons.draw(ui.canvas, Icon.GLOBE, 338f, 46f, 30f, Theme.TEXT_DIM, ui.paintForIcons())
        val url = tab?.url?.takeIf { it.isNotBlank() } ?: "Search or type a web address"
        ui.text(url, 364f, 54f, 23f, if (tab?.url.isNullOrBlank()) Theme.TEXT_FAINT else Theme.TEXT, false, com.vrbox.player.ui.Align.LEFT, 404f)
        ui.hit("ov.br.addr", 304f, 14f, 478f, 64f)

        val bookmarked = prefs.bookmarks.any { it.url == tab?.url && tab?.url?.isNotBlank() == true }
        ui.iconButton("ov.br.star", 790f, y, 64f, bh, if (bookmarked) Icon.STAR_ON else Icon.STAR)
        ui.iconButton("ov.br.bookmarks", 860f, y, 84f, bh, Icon.BOOKMARK, "Marks")
        ui.iconButton("ov.br.history", 950f, y, 84f, bh, Icon.HISTORY, "History")
        ui.iconButton("ov.br.ext", 1040f, y, 84f, bh, Icon.EXTENSIONS, "Add-ons")
        ui.iconButton("ov.br.kb", 1130f, y, 64f, bh, Icon.KEYBOARD)
        ui.iconButton("ov.br.home", 1200f, y, 64f, bh, Icon.HOME)

        // loading bar
        if (tab != null && tab.loading) {
            ui.roundRect(0f, 90f, 1280f * (tab.progress.coerceIn(0, 100) / 100f), 4f, 0f, Theme.ACCENT)
        }
        // fullscreen hint area to bring the toolbar back
        if (tab?.fullscreen == true) {
            ui.roundRect(0f, 0f, 1280f, 8f, 0f, 0x66FFFFFF)
        }
    }

    private fun drawScrim(ui: UiCanvas) {
        ui.roundRect(0f, 0f, 1280f, 720f, 0f, Theme.SCRIM)
    }

    private fun drawConfirm(ui: UiCanvas) {
        drawScrim(ui)
        val item = selectedForDelete
        ui.panel(250f, 170f, 780f, 380f, 32f)
        ui.circle(370f, 262f, 40f, 0x33E5484D)
        Icons.draw(ui.canvas, Icon.TRASH, 370f, 262f, 44f, 0xFFFF8A8F.toInt(), ui.paintForIcons())
        ui.text("Delete this video?", 432f, 262f, 38f, Theme.TEXT, true)
        ui.text("“${item?.title ?: ""}”", 432f, 306f, 26f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 560f)
        ui.wrap("The file is removed from your phone storage. This cannot be undone.", 296f, 372f, 690f, 24f, Theme.TEXT_DIM, false, 2, 32f)
        ui.button("ov.confirm.no", 296f, 456f, 340f, 72f, "Cancel", Theme.BTN_SECONDARY, 28f, Icon.CLOSE)
        ui.button("ov.confirm.yes", 652f, 456f, 340f, 72f, "Delete", Theme.BTN_DANGER, 28f, Icon.TRASH)
    }

    private fun drawTabsList(ui: UiCanvas) {
        drawScrim(ui)
        ui.panel(150f, 96f, 980f, 570f, 30f)
        ui.text("Tabs", 190f, 156f, 34f, Theme.TEXT, true)
        ui.text("${browser.tabs.size} open", 1090f, 156f, 22f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.RIGHT)
        val tabs = browser.tabs
        if (tabs.isEmpty()) {
            ui.text("No tabs yet", 640f, 340f, 28f, Theme.TEXT_DIM, true, com.vrbox.player.ui.Align.CENTER)
        }
        val maxRows = 4
        for (i in 0 until min(tabs.size, maxRows)) {
            val t = tabs[i]
            val y = 180f + i * 92f
            val active = i == browser.current
            ui.roundRect(180f, y, 920f, 80f, 20f, if (active) 0xFF22386E.toInt() else Theme.PANEL_SOFT)
            if (active) ui.roundRectStroke(181f, y + 1f, 918f, 78f, 20f, Theme.ACCENT, 3f)
            ui.text(t.title.ifBlank { "New tab" }, 206f, y + 36f, 25f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 690f)
            ui.text(t.url, 206f, y + 63f, 19f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 690f)
            ui.iconButton("ov.tab.close:$i", 1016f, y + 10f, 64f, 60f, Icon.CLOSE)
            ui.hit("ov.tab.sel:$i", 180f, y, 826f, 80f)
        }
        if (tabs.size > maxRows) {
            ui.text("+ ${tabs.size - maxRows} more tabs (close one to see them)", 640f, 556f, 20f, Theme.TEXT_FAINT, false, com.vrbox.player.ui.Align.CENTER)
        }
        ui.button("ov.tab.new", 180f, 590f, 260f, 56f, "New tab", Theme.BTN_PRIMARY, 24f, Icon.PLUS)
        ui.button("ov.close", 980f, 590f, 120f, 56f, "Close", Theme.BTN_SECONDARY, 24f)
    }

    private fun drawExtensions(ui: UiCanvas) {
        drawScrim(ui)
        ui.panel(110f, 60f, 1060f, 620f, 30f)
        ui.text("Extensions", 150f, 122f, 34f, Theme.TEXT, true)
        ui.text("Firefox WebExtensions supported by GeckoView. Only install add-ons you trust.", 150f, 154f, 20f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 900f)

        if (extFileMode) {
            ui.text("Install .xpi from Download", 150f, 204f, 27f, Theme.TEXT, true)
            if (xpiFiles.isEmpty()) {
                ui.text("No .xpi files found in /Download", 640f, 340f, 26f, Theme.TEXT_DIM, true, com.vrbox.player.ui.Align.CENTER)
            }
            for (i in 0 until min(xpiFiles.size, 5)) {
                val f = xpiFiles[i]
                val y = 224f + i * 76f
                ui.roundRect(150f, y, 980f, 64f, 18f, Theme.PANEL_SOFT)
                Icons.draw(ui.canvas, Icon.EXTENSIONS, 190f, y + 32f, 32f, Theme.TEXT_DIM, ui.paintForIcons())
                ui.text(f.name, 226f, y + 42f, 24f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 700f)
                ui.text("${(f.length() / 1024)} KB", 1110f, y + 42f, 20f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.RIGHT)
                ui.hit("ov.ext.file:$i", 150f, y, 980f, 64f)
            }
            ui.button("ov.ext.back", 150f, 610f, 220f, 54f, "Back", Theme.BTN_SECONDARY, 24f, Icon.BACK)
            ui.button("ov.close", 990f, 610f, 140f, 54f, "Close", Theme.BTN_SECONDARY, 24f)
            return
        }

        val exts = browser.extensionsList
        if (exts.isEmpty()) {
            ui.roundRect(150f, 190f, 980f, 190f, 22f, Theme.PANEL_SOFT)
            ui.text("No extensions installed yet", 640f, 262f, 30f, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
            ui.wrap(
                "Install a Firefox-compatible WebExtension (.xpi) from a https link or copy the .xpi file into the Download folder and install it from there.",
                250f, 304f, 780f, 22f, Theme.TEXT_DIM, false, 2, 30f
            )
        }
        for (i in 0 until min(exts.size, 4)) {
            val ext = exts[i]
            val y = 190f + i * 92f
            val enabled = ext.metaData.enabled
            ui.roundRect(150f, y, 980f, 80f, 20f, Theme.PANEL_SOFT)
            ui.text(ext.metaData.name ?: ext.id, 176f, y + 36f, 26f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 560f)
            val ver = ext.metaData.version ?: ""
            val desc = ext.metaData.description ?: ""
            ui.text((if (ver.isNotEmpty()) "v$ver  •  " else "") + desc, 176f, y + 63f, 19f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 620f)
            ui.chip(716f, y + 24f, if (enabled) "Enabled" else "Disabled", if (enabled) 0xFF1F7A4D.toInt() else 0xFF3A4258.toInt(), Theme.TEXT, 18f)
            ui.button("ov.ext.toggle:$i", 850f, y + 12f, 140f, 56f, if (enabled) "Disable" else "Enable", Theme.BTN_SECONDARY, 21f)
            ui.iconButton("ov.ext.remove:$i", 1002f, y + 12f, 108f, 56f, Icon.TRASH, "Remove", color = 0xFFFF9AA0.toInt())
        }
        if (exts.size > 4) {
            ui.text("+ ${exts.size - 4} more installed", 640f, 560f, 20f, Theme.TEXT_FAINT, false, com.vrbox.player.ui.Align.CENTER)
        }
        ui.button("ov.ext.install_url", 150f, 600f, 310f, 58f, "Install from URL", Theme.BTN_PRIMARY, 23f, Icon.LINK)
        ui.button("ov.ext.install_file", 476f, 600f, 330f, 58f, "Install .xpi from Download", Theme.BTN_SECONDARY, 22f, Icon.FOLDER)
        ui.button("ov.ext.refresh", 822f, 600f, 130f, 58f, "Refresh", Theme.BTN_SECONDARY, 22f)
        ui.button("ov.close", 968f, 600f, 162f, 58f, "Close", Theme.BTN_SECONDARY, 24f)
    }

    private fun drawBookmarkList(ui: UiCanvas, list: List<Bookmark>, title: String, history: Boolean) {
        drawScrim(ui)
        ui.panel(150f, 96f, 980f, 570f, 30f)
        ui.text(title, 190f, 156f, 34f, Theme.TEXT, true)
        ui.text("${list.size} items", 1090f, 156f, 22f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.RIGHT)
        if (list.isEmpty()) {
            ui.text(if (history) "No history yet" else "No bookmarks yet", 640f, 340f, 28f, Theme.TEXT_DIM, true, com.vrbox.player.ui.Align.CENTER)
        }
        val prefix = if (history) "ov.his" else "ov.bmk"
        for (i in 0 until min(list.size, 5)) {
            val b = list[i]
            val y = 180f + i * 78f
            ui.roundRect(180f, y, 920f, 68f, 18f, Theme.PANEL_SOFT)
            ui.text(b.title.ifBlank { b.url }, 204f, y + 30f, 23f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 760f)
            ui.text(b.url, 204f, y + 55f, 18f, Theme.TEXT_DIM, false, com.vrbox.player.ui.Align.LEFT, 760f)
            ui.hit("$prefix.open:$i", 180f, y, 840f, 68f)
            ui.iconButton("$prefix.del:$i", 1028f, y + 6f, 64f, 56f, Icon.CLOSE)
        }
        if (list.size > 5) {
            ui.text("Showing 5 of ${list.size}", 640f, 578f, 19f, Theme.TEXT_FAINT, false, com.vrbox.player.ui.Align.CENTER)
        }
        if (history) {
            ui.button("ov.his.clear", 180f, 596f, 210f, 54f, "Clear history", Theme.BTN_SECONDARY, 22f)
        } else {
            ui.button("ov.bmk.add", 180f, 596f, 280f, 54f, "Bookmark current page", Theme.BTN_PRIMARY, 22f, Icon.STAR)
        }
        ui.button("ov.close", 1040f, 596f, 100f, 54f, "Close", Theme.BTN_SECONDARY, 22f)
    }

    private fun drawInfo(ui: UiCanvas) {
        drawScrim(ui)
        ui.panel(180f, 70f, 920f, 600f, 32f)
        ui.text("Before you put the phone in the box", 220f, 132f, 34f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 840f)
        val lines = listOf(
            "Your VR box needs an opening for the REAR camera. Hand tracking uses the rear camera to see your hand in front of you.",
            "The mouse-arrow cursor shows where your hand or mouse points. It stays visible in the air even when you are not pointing at a screen.",
            "Pinch thumb + index finger  →  click",
            "Pinch and move  →  drag sliders, scroll lists, pan web pages, seek videos",
            "Two fingers up (index + middle) and move up / down  →  scroll in the air",
            "Open palm held 1 second  →  show / hide the menu.   Swipe left / right  →  back / forward.   Fist 1 s  →  recenter",
            "Bluetooth mouse: move = pointer, left button = click / drag, wheel = scroll, right button = back",
            "Multi-screen: Home → Multi-screen. Open 1–3 screens, then use Arrange mode to move and resize each one.",
            "If no hand is seen, look at a button for 2 seconds (gaze cursor)."
        )
        var y = 192f
        for (l in lines) {
            ui.circle(238f, y - 8f, 6f, Theme.ACCENT)
            y = ui.wrap(l, 262f, y, 790f, 24f, Theme.TEXT, false, 2, 32f) + 40f
        }
        ui.button("ov.info.close", 420f, 588f, 440f, 62f, "Got it", Theme.BTN_PRIMARY, 26f, Icon.CHECK)
    }

    // ------------------------------------------------------------------ keyboard

    private fun drawKeyboard(ui: UiCanvas) {
        // dim the area above the keyboard
        ui.roundRect(0f, 0f, 1280f, 272f, 0f, 0x66000000)
        ui.panel(40f, 266f, 1200f, 450f, 30f, 0xF2141C30.toInt())
        ui.text(kbTitle, 62f, 300f, 24f, Theme.TEXT, true, com.vrbox.player.ui.Align.LEFT, 900f)
        ui.roundRect(60f, 310f, 1160f, 52f, 16f, 0xFF0B1020.toInt())
        ui.roundRectStroke(61f, 311f, 1158f, 50f, 16f, Theme.STROKE, 1.5f)
        val shown = if (ui.measure(kbText, 28f, false) > 1100f) "…" + kbText.takeLast(60) else kbText
        ui.text(shown + "|", 78f, 346f, 28f, if (kbText.isEmpty()) Theme.TEXT_FAINT else Theme.TEXT, false, com.vrbox.player.ui.Align.LEFT, 1128f)
        ui.hit("ov.kb.field", 60f, 310f, 1160f, 52f)

        val areaX = 60f
        val areaW = 1160f
        val gap = 6f
        val keyH = 50f
        val y0 = 372f
        val rowStep = keyH + gap

        fun key(x: Float, y: Float, w: Float, label: String, id: String, active: Boolean = false, icon: Icon? = null, size: Float = 28f) {
            ui.roundRect(x, y, w, keyH, 12f, if (active) Theme.ACCENT else 0xFF243152.toInt())
            if (icon != null) {
                Icons.draw(ui.canvas, icon, x + w / 2f, y + keyH / 2f, 28f, Theme.TEXT, ui.paintForIcons())
            } else {
                ui.text(label, x + w / 2f, y + keyH / 2f + size * 0.36f, size, Theme.TEXT, true, com.vrbox.player.ui.Align.CENTER)
            }
            ui.hit(id, x, y, w, keyH)
        }

        if (!kbBangla) {
            val rows = listOf("qwertyuiop", "asdfghjkl")
            val kw10 = (areaW - 9 * gap) / 10f
            for ((r, row) in rows.withIndex()) {
                val y = y0 + r * rowStep
                val total = row.length * kw10 + (row.length - 1) * gap
                var x = areaX + (areaW - total) / 2f
                for (ch in row) {
                    val label = if (kbShift) ch.uppercaseChar().toString() else ch.toString()
                    key(x, y, kw10, label, "ov.kb.key:$ch")
                    x += kw10 + gap
                }
            }
            // third row: shift + zxcvbnm + backspace
            val y = y0 + 2 * rowStep
            val wide = 130f
            val kw = (areaW - 2 * wide - 7 * kw10 - 5 * gap) / 7f
            val total = 2 * wide + 7 * kw + 8 * gap
            var x = areaX + (areaW - total) / 2f
            key(x, y, wide, "", "ov.kb.shift", active = kbShift, icon = Icon.UP)
            x += wide + gap
            for (ch in "zxcvbnm") {
                val label = if (kbShift) ch.uppercaseChar().toString() else ch.toString()
                key(x, y, kw, label, "ov.kb.key:$ch")
                x += kw + gap
            }
            key(x, y, wide, "", "ov.kb.back", icon = Icon.BACK)
        } else {
            val rows = listOf(
                "অআইঈউঊএঐওঔ",
                "কখগঘঙচছজঝঞ",
                "টঠডঢণতথদধন",
                "পফবভমযরলশষ",
                "সহড়ঢ়য়ৎংঃঁ্"
            )
            val kw = (areaW - 9 * gap) / 10f
            for ((r, row) in rows.withIndex()) {
                val y = y0 + r * rowStep
                var x = areaX
                for (ch in row) {
                    key(x, y, kw, ch.toString(), "ov.kb.key:$ch")
                    x += kw + gap
                }
            }
        }

        // control row
        val cy = 654f
        val ch = 50f
        ui.button("ov.kb.lang", 56f, cy, 166f, ch, if (kbBangla) "English" else "বাংলা", Theme.BTN_ACTIVE, 23f)
        ui.iconButton("ov.kb.voice", 230f, cy, 140f, ch, Icon.MIC, "Voice", active = voice.listening)
        ui.button("ov.kb.space", 378f, cy, 380f, ch, "Space", Theme.BTN_SECONDARY, 23f)
        ui.iconButton("ov.kb.back", 766f, cy, 104f, ch, Icon.BACK)
        ui.button("ov.kb.cancel", 878f, cy, 148f, ch, "Cancel", Theme.BTN_SECONDARY, 23f)
        ui.button("ov.kb.done", 1034f, cy, 184f, ch, "Done", Theme.BTN_PRIMARY, 24f, Icon.CHECK)
    }

    companion object {
        private const val TAG = "VRBoxSession"
    }
}
