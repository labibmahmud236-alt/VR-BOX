package com.vrbox.player.browser

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.vrbox.player.R
import com.vrbox.player.core.AppPrefs
import com.vrbox.player.core.Bookmark
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File

/**
 * Firefox GeckoView browser rendered off-screen for VR.
 *
 * A VirtualDisplay hosts a Presentation with GeckoView. The composited frames arrive in an
 * ImageReader; the renderer uploads the newest frame into a GL texture and draws it on the
 * floating screen. Hand input is forwarded to GeckoSession (touch through PanZoomController,
 * typed text through SessionTextInput's InputConnection).
 */
class GeckoBrowser(private val activity: Activity, private val prefs: AppPrefs) {

    interface Listener {
        fun onBrowserChanged()
        fun onExtensionsChanged()
        fun onStatus(message: String)
    }

    class Tab(val session: GeckoSession) {
        @Volatile var title: String = "New tab"
        @Volatile var url: String = ""
        @Volatile var canGoBack: Boolean = false
        @Volatile var canGoForward: Boolean = false
        @Volatile var progress: Int = 0
        @Volatile var fullscreen: Boolean = false
        @Volatile var loading: Boolean = false
    }

    var listener: Listener? = null

    val width = 1280
    val height = 720

    val tabs = ArrayList<Tab>()
    @Volatile var current: Int = 0
        private set
    @Volatile var isReady: Boolean = false
        private set
    @Volatile var lastError: String = ""
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var runtime: GeckoRuntime? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var geckoView: GeckoView? = null
    private var imageReader: ImageReader? = null
    private var touchDownTime = 0L

    @Volatile private var extensions: List<WebExtension> = emptyList()
    val extensionsList: List<WebExtension> get() = extensions

    // ------------------------------------------------------------------ lifecycle

    /** Creates the runtime, the virtual display and the first tab. Safe to call repeatedly. */
    fun start() {
        if (runtime != null) return
        try {
            val rt = GeckoRuntime.getDefault(activity.applicationContext)
            runtime = rt
            try {
                rt.webExtensionController.promptDelegate = AllowPromptDelegate()
            } catch (e: Exception) {
                Log.w(TAG, "prompt delegate", e)
            }

            val dm = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            imageReader = reader
            reader.setOnImageAvailableListener({ /* frames are polled by acquireFrame() */ }, mainHandler)
            val dpi = 320
            val vd = dm.createVirtualDisplay(
                "vrbox-browser", width, height, dpi, reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
            )
            display = vd

            val displayObj = vd.display
            val displayContext = activity.createDisplayContext(displayObj)
            val pres = Presentation(displayContext, displayObj, R.style.Theme_VRBox_Presentation)
            pres.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            val gv = GeckoView(displayContext)
            geckoView = gv
            pres.setContentView(gv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            pres.show()
            presentation = pres
            isReady = true
            refreshExtensions()
            Log.i(TAG, "GeckoView browser ready")
        } catch (e: Exception) {
            lastError = "Browser failed to start: ${e.message}"
            Log.e(TAG, "browser start failed", e)
            listener?.onStatus(lastError)
        }
    }

    /** Stops rendering and closes all tabs. The GeckoRuntime stays alive for a fast restart. */
    fun stop() {
        mainHandler.post {
            try {
                geckoView?.releaseSession()
            } catch (_: Exception) {
            }
            for (t in tabs) {
                try {
                    t.session.setActive(false)
                    t.session.close()
                } catch (_: Exception) {
                }
            }
            tabs.clear()
            current = 0
            try {
                presentation?.dismiss()
            } catch (_: Exception) {
            }
            presentation = null
            geckoView = null
            isReady = false
        }
    }

    /** Full release. */
    fun shutdown() {
        stop()
        try {
            display?.release()
        } catch (_: Exception) {
        }
        display = null
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
        runtime = null
    }

    // ------------------------------------------------------------------ tabs

    private fun createTab(): Tab {
        val rt = runtime ?: throw IllegalStateException("Browser not started")
        val session = GeckoSession()
        val tab = Tab(session)

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) {
                tab.title = title?.takeIf { it.isNotBlank() } ?: tab.url
                notifyChanged()
            }

            override fun onFullScreen(s: GeckoSession, fullScreen: Boolean) {
                tab.fullscreen = fullScreen
                notifyChanged()
            }

            override fun onCrash(s: GeckoSession) {
                Log.w(TAG, "content process crashed, reloading")
                try {
                    s.reload()
                } catch (_: Exception) {
                }
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(s: GeckoSession, url: String) {
                tab.url = url ?: tab.url
                tab.loading = true
                tab.progress = 5
                notifyChanged()
            }

            override fun onPageStop(s: GeckoSession, success: Boolean) {
                tab.loading = false
                tab.progress = 100
                notifyChanged()
            }

            override fun onProgressChange(s: GeckoSession, progress: Int) {
                tab.progress = progress
                notifyChanged()
            }
        }

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank()) {
                    tab.url = url
                    if (url.startsWith("http://") || url.startsWith("https://")) recordHistory(tab.title, url)
                }
                notifyChanged()
            }

            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
                notifyChanged()
            }

            override fun onCanGoForward(s: GeckoSession, canGoForward: Boolean) {
                tab.canGoForward = canGoForward
                notifyChanged()
            }

            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (uri.isBlank()) return null
                val newTab = createTab()
                tabs.add(newTab)
                selectTab(tabs.size - 1)
                newTab.session.loadUri(uri)
                return GeckoResult.fromValue(newTab.session)
            }
        }

        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                s: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int> {
                val allow = perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
                    perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE
                return GeckoResult.fromValue(
                    if (allow) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                )
            }
        }

        session.open(rt)
        return tab
    }

    /** Opens a new tab and selects it. Call on the main thread. */
    fun newTab(url: String? = null): Int {
        if (runtime == null) start()
        val rt = runtime ?: return -1
        return try {
            val tab = createTab()
            tabs.add(tab)
            val idx = tabs.size - 1
            selectTab(idx)
            tab.session.loadUri(url?.takeIf { it.isNotBlank() } ?: "about:blank")
            idx
        } catch (e: Exception) {
            lastError = "New tab failed: ${e.message}"
            listener?.onStatus(lastError)
            -1
        }
    }

    fun selectTab(index: Int) {
        if (index !in tabs.indices) return
        current = index
        val gv = geckoView
        for ((i, t) in tabs.withIndex()) {
            try {
                t.session.setActive(i == index)
                t.session.setFocused(i == index)
            } catch (_: Exception) {
            }
        }
        if (gv != null) {
            val tab = tabs[index]
            try {
                gv.releaseSession()
            } catch (_: Exception) {
            }
            try {
                gv.setSession(tab.session)
            } catch (e: Exception) {
                Log.w(TAG, "setSession", e)
            }
            try {
                tab.session.textInput.setView(gv)
            } catch (e: Exception) {
                Log.w(TAG, "textInput view", e)
            }
        }
        notifyChanged()
    }

    fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val tab = tabs.removeAt(index)
        try {
            tab.session.setActive(false)
            tab.session.close()
        } catch (_: Exception) {
        }
        if (tabs.isEmpty()) {
            newTab(null)
        } else {
            val newIndex = index.coerceAtMost(tabs.size - 1)
            // Force a rebind because the current index may now point at a different tab.
            geckoView?.let {
                try {
                    it.releaseSession()
                } catch (_: Exception) {
                }
            }
            current = -1
            selectTab(newIndex)
        }
        notifyChanged()
    }

    /** Called when VR switches into or out of browser mode. */
    fun setForeground(foreground: Boolean) {
        for ((i, t) in tabs.withIndex()) {
            try {
                t.session.setActive(foreground && i == current)
                t.session.setFocused(foreground && i == current)
            } catch (_: Exception) {
            }
        }
    }

    fun currentTab(): Tab? = tabs.getOrNull(current)

    fun loadUrl(url: String) {
        val tab = currentTab() ?: return
        mainHandler.post {
            try {
                tab.session.loadUri(url)
            } catch (e: Exception) {
                listener?.onStatus("Cannot open: ${e.message}")
            }
        }
    }

    fun goBack() {
        currentTab()?.session?.goBack()
    }

    fun goForward() {
        currentTab()?.session?.goForward()
    }

    fun reload() {
        currentTab()?.session?.reload()
    }

    fun stopLoading() {
        currentTab()?.session?.stop()
    }

    // ------------------------------------------------------------------ input

    /** Touch input in virtual-display pixels (0..1280, 0..720). */
    fun touchDown(x: Float, y: Float) {
        touchDownTime = SystemClock.uptimeMillis()
        sendTouch(MotionEvent.ACTION_DOWN, x, y, touchDownTime)
    }

    fun touchMove(x: Float, y: Float) {
        if (touchDownTime == 0L) touchDownTime = SystemClock.uptimeMillis()
        sendTouch(MotionEvent.ACTION_MOVE, x, y, touchDownTime)
    }

    fun touchUp(x: Float, y: Float) {
        val down = if (touchDownTime == 0L) SystemClock.uptimeMillis() else touchDownTime
        sendTouch(MotionEvent.ACTION_UP, x, y, down)
        touchDownTime = 0L
    }

    /** Quick tap without tracking. */
    fun tap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        sendTouch(MotionEvent.ACTION_DOWN, x, y, now)
        sendTouch(MotionEvent.ACTION_UP, x, y, now)
    }

    fun cancelTouch() {
        if (touchDownTime != 0L) {
            sendTouch(MotionEvent.ACTION_CANCEL, 0f, 0f, touchDownTime)
            touchDownTime = 0L
        }
    }

    /**
     * Mouse-wheel / air scroll. [dyPx] > 0 scrolls the page down, < 0 scrolls up.
     * Sends a scroll event to the off-screen GeckoView.
     */
    fun scrollBy(dxPx: Float, dyPx: Float) {
        val dx = if (dxPx == 0f) 0f else dxPx * 0.05f
        val dy = if (dyPx == 0f) 0f else dyPx * 0.05f
        mainHandler.post {
            try {
                val now = SystemClock.uptimeMillis()
                val props = MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_MOUSE
                }
                val coords = MotionEvent.PointerCoords().apply {
                    x = width / 2f
                    y = height / 2f
                    setAxisValue(MotionEvent.AXIS_VSCROLL, -dy)
                    setAxisValue(MotionEvent.AXIS_HSCROLL, -dx)
                }
                val ev = MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_SCROLL, 1,
                    arrayOf(props), arrayOf(coords),
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0
                )
                val gv = geckoView
                val handled = if (gv != null) gv.dispatchGenericMotionEvent(ev) else false
                if (!handled) {
                    // Fallback: let the pan-zoom controller try the same scroll event.
                    currentTab()?.session?.let { s ->
                        try {
                            s.panZoomController.onTouchEvent(ev)
                        } catch (_: Exception) {
                        }
                    }
                }
                ev.recycle()
            } catch (e: Exception) {
                Log.w(TAG, "scroll", e)
            }
        }
    }

    private fun sendTouch(action: Int, x: Float, y: Float, downTime: Long) {
        val tab = currentTab() ?: return
        try {
            val now = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(
                downTime, now, action,
                x.coerceIn(0f, width - 1f), y.coerceIn(0f, height - 1f),
                0
            )
            tab.session.panZoomController.onTouchEvent(ev)
            ev.recycle()
        } catch (e: Exception) {
            Log.w(TAG, "touch", e)
        }
    }

    private fun inputConnection(): InputConnection? {
        val tab = currentTab() ?: return null
        return try {
            tab.session.textInput.onCreateInputConnection(EditorInfo())
        } catch (e: Exception) {
            Log.w(TAG, "input connection", e)
            null
        }
    }

    /** Types text into the focused field of the web page. */
    fun typeText(text: String) {
        mainHandler.post {
            try {
                inputConnection()?.commitText(text, 1)
            } catch (e: Exception) {
                Log.w(TAG, "typeText", e)
            }
        }
    }

    fun deleteBack() {
        mainHandler.post {
            try {
                inputConnection()?.deleteSurroundingText(1, 0)
            } catch (e: Exception) {
                Log.w(TAG, "deleteBack", e)
            }
        }
    }

    fun pressEnter() {
        mainHandler.post {
            try {
                inputConnection()?.performEditorAction(EditorInfo.IME_ACTION_GO)
            } catch (e: Exception) {
                Log.w(TAG, "pressEnter", e)
            }
        }
    }

    // ------------------------------------------------------------------ frames

    /** Newest composited browser frame, or null. Caller must close the image. */
    fun acquireFrame(): Image? {
        val r = imageReader ?: return null
        return try {
            r.acquireLatestImage()
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ extensions

    fun refreshExtensions() {
        val rt = runtime ?: return
        try {
            rt.webExtensionController.list().accept({ list ->
                extensions = list?.filter { !it.isBuiltIn } ?: emptyList()
                listener?.onExtensionsChanged()
            }, { e ->
                Log.w(TAG, "list extensions: ${e?.message}")
                listener?.onExtensionsChanged()
            })
        } catch (e: Exception) {
            Log.w(TAG, "refreshExtensions", e)
        }
    }

    /** Install a Firefox-compatible WebExtension from an https URL (or file://). */
    fun installFromUrl(url: String) {
        val rt = runtime ?: return
        mainHandler.post {
            try {
                val method = if (url.startsWith("file:")) WebExtensionController.INSTALLATION_METHOD_FROM_FILE
                else WebExtensionController.INSTALLATION_METHOD_MANAGER
                rt.webExtensionController.install(url, method).accept({ ext ->
                    listener?.onStatus("Installed ${ext?.metaData?.name ?: "extension"}")
                    refreshExtensions()
                }, { e ->
                    listener?.onStatus("Install failed: ${e?.message ?: "not a compatible extension"}")
                    refreshExtensions()
                })
            } catch (e: Exception) {
                listener?.onStatus("Install failed: ${e.message}")
            }
        }
    }

    fun installFromFile(path: String) {
        val f = File(path)
        if (!f.exists()) {
            listener?.onStatus("File not found: $path")
            return
        }
        installFromUrl("file://${f.absolutePath}")
    }

    fun setExtensionEnabled(ext: WebExtension, enabled: Boolean) {
        val rt = runtime ?: return
        mainHandler.post {
            try {
                val res = if (enabled) rt.webExtensionController.enable(ext, WebExtensionController.EnableSource.USER)
                else rt.webExtensionController.disable(ext, WebExtensionController.EnableSource.USER)
                res.accept({
                    listener?.onStatus((if (enabled) "Enabled " else "Disabled ") + ext.metaData.name)
                    refreshExtensions()
                }, { e ->
                    listener?.onStatus("Failed: ${e?.message}")
                    refreshExtensions()
                })
            } catch (e: Exception) {
                listener?.onStatus("Failed: ${e.message}")
            }
        }
    }

    fun uninstallExtension(ext: WebExtension) {
        val rt = runtime ?: return
        mainHandler.post {
            try {
                rt.webExtensionController.uninstall(ext).accept({
                    listener?.onStatus("Removed ${ext.metaData.name}")
                    refreshExtensions()
                }, { e ->
                    listener?.onStatus("Remove failed: ${e?.message}")
                    refreshExtensions()
                })
            } catch (e: Exception) {
                listener?.onStatus("Remove failed: ${e.message}")
            }
        }
    }

    /** .xpi files the user put in Download (so they can be installed offline in VR). */
    fun findXpiFiles(): List<File> {
        val out = ArrayList<File>()
        try {
            @Suppress("DEPRECATION")
            val dl = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            dl.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".xpi", ignoreCase = true)) out.add(f)
            }
        } catch (_: Exception) {
        }
        return out.sortedBy { it.name.lowercase() }
    }

    // ------------------------------------------------------------------ helpers

    private fun recordHistory(title: String, url: String) {
        if (url.startsWith("about:")) return
        try {
            val list = prefs.history.toMutableList()
            list.removeAll { it.url == url }
            list.add(0, Bookmark(title.ifBlank { url }, url))
            prefs.history = list.take(60)
        } catch (_: Exception) {
        }
    }

    private fun notifyChanged() {
        try {
            listener?.onBrowserChanged()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "VRBoxBrowser"
        const val YOUTUBE_URL = "https://www.youtube.com/"
        const val YOUTUBE_TV_URL = "https://www.youtube.com/tv"
    }
}
