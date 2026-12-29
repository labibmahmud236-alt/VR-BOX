package com.vrbox.player.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.Image
import android.opengl.GLES30
import android.opengl.GLES11Ext
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import com.vrbox.player.core.AppPrefs
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Stereo VR renderer.
 *
 * Pass 1 renders each eye into an off-screen texture: the 360° scene sphere, the floating
 * screen (UI page / video / browser), the overlay layer and the cursor.
 * Pass 2 blits both eye textures to the screen with barrel (lens) distortion correction and
 * the brightness setting.
 *
 * Eye separation, lens distortion, screen size / distance / curvature come from [AppPrefs]
 * and apply live.
 */
class VrRenderer(
    private val context: Context,
    private val prefs: AppPrefs,
    private val head: HeadTracker
) : GLSurfaceView.Renderer, GlPort {

    interface Delegate {
        fun onTick(now: Long)
        fun onVideoSurface(st: SurfaceTexture)
        fun acquireBrowserFrame(): Image?
        /** Called from onSurfaceCreated after GL objects exist again. */
        fun onGlReady()
    }

    var delegate: Delegate? = null

    // ---- state written by VrSession (all on the GL thread) ----
    private var contentKind = CONTENT_UI
    private var videoSbs = false
    private var videoFlip = false
    private var overlayVisible = false
    private var cursorVisible = false
    private var cursorU = 0.5f
    private var cursorV = 0.5f
    private var cursorDwell = 0f
    private val videoMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private var pendingContent: Bitmap? = null
    private var contentDirty = false
    private var pendingOverlay: Bitmap? = null
    private var overlayDirty = false

    private var sceneRequested = ""
    private var sceneLoadedId = ""
    @Volatile private var pendingSceneBitmap: Bitmap? = null
    @Volatile private var pendingSceneId: String? = null
    private val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "vrbox-scene") }
    private val mesh = ScreenMesh()
    private var screenVboDirty = true

    // ------------------------------------------------------------------ GL objects
    private var glReady = false
    private var oesSupported = false
    private var frameErrorCount = 0
    private var viewW = 1
    private var viewH = 1
    private var eyeW = 1
    private var eyeH = 1

    private var pSphere = 0
    private var pSphereOes = 0
    private var pScreen = 0
    private var pScreenOes = 0
    private var pDistort = 0
    private var pCursor = 0

    private var sphereVbo = 0
    private var sphereIbo = 0
    private var sphereIndexCount = 0
    private var screenVbo = 0
    private var cursorVbo = 0
    private var distortVbo = 0

    private var sceneTex = 0
    private var contentTex = 0
    private var overlayTex = 0
    private var browserTex = 0
    private var videoTex = 0
    private var cursorTex = 0
    private var dwellTex = 0
    private var browserTexW = 0
    private var browserTexH = 0
    private var cursorSt: SurfaceTexture? = null

    private var fbo = IntArray(2)
    private var eyeTex = IntArray(2)

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val eyeView = FloatArray(16)
    private val mvp = FloatArray(16)
    private val tmp = FloatArray(16)
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val cursorVerts = FloatArray(4 * 5)
    private var lastDwellDrawn = -1f
    private var frameCount = 0
    private var fpsWindowStart = 0L
    @Volatile var renderFps: Float = 0f
        private set
    private var browserFrameSeen = false

    // ------------------------------------------------------------------ GlPort

    override fun raycast(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): ScreenHit? {
        val w = prefs.screenSizeM
        val h = w * 9f / 16f
        if (mesh.rebuild(w, h, prefs.screenCurve, prefs.screenDistanceM)) {
            screenVboDirty = true
        }
        return mesh.raycast(ox, oy, oz, dx, dy, dz)
    }

    override fun uploadContentBitmap(bmp: Bitmap) {
        pendingContent = bmp
        contentDirty = true
    }

    override fun uploadOverlayBitmap(bmp: Bitmap) {
        pendingOverlay = bmp
        overlayDirty = true
    }

    override fun setScene(id: String, file: String) {
        if (id == sceneLoadedId && sceneLoadedId.isNotEmpty()) return
        if (id == sceneRequested) return
        sceneRequested = id
        ioExecutor.execute {
            try {
                var bmp = decodeScene(file, 1)
                if (bmp == null) bmp = decodeScene(file, 2)
                if (bmp != null) {
                    pendingSceneId = id
                    pendingSceneBitmap = bmp
                    Log.i(TAG, "Scene decoded: $id ${bmp.width}x${bmp.height}")
                } else {
                    Log.w(TAG, "Scene decode returned null: $file")
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Scene load failed: $file", e)
            }
        }
    }

    private fun decodeScene(file: String, sample: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sample
            inScaled = false
        }
        return context.assets.open(file).use { BitmapFactory.decodeStream(it, null, opts) }
    }

    override fun setContentKind(kind: Int, sbs: Boolean, flip: Boolean) {
        contentKind = kind
        videoSbs = sbs
        videoFlip = flip
    }

    override fun setOverlayVisible(visible: Boolean) {
        overlayVisible = visible
    }

    override fun setCursor(visible: Boolean, u: Float, v: Float, dwell: Float) {
        cursorVisible = visible
        cursorU = u
        cursorV = v
        cursorDwell = dwell
    }

    override fun setVideoMatrix(m: FloatArray) {
        System.arraycopy(m, 0, videoMatrix, 0, 16)
    }

    /** True once at least one browser frame has been uploaded (after start). */
    fun hasBrowserFrame(): Boolean = browserFrameSeen

    // ------------------------------------------------------------------ GLSurfaceView.Renderer

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        Log.i(TAG, "onSurfaceCreated")
        try {
            setupGl()
            glReady = true
            Log.i(TAG, "GL ready (oes=$oesSupported)")
        } catch (e: Throwable) {
            glReady = false
            Log.e(TAG, "GL setup failed", e)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(2)
        viewH = height.coerceAtLeast(2)
        eyeW = (viewW / 2).coerceAtLeast(1)
        eyeH = viewH
        setupEyeTargets()
        Log.i(TAG, "onSurfaceChanged: ${viewW}x${viewH}, eye ${eyeW}x${eyeH}")
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = android.os.SystemClock.uptimeMillis()
        // A failure in the session logic must never stop the renderer from drawing.
        try {
            delegate?.onTick(now)
        } catch (e: Throwable) {
            if (frameErrorCount++ % 60 == 0) Log.e(TAG, "session tick failed", e)
        }
        if (!glReady) return
        try {
            uploadPending()
            drawFrame(now)
        } catch (e: Throwable) {
            if (frameErrorCount++ % 60 == 0) Log.e(TAG, "draw failed", e)
        }
        countFps(now)
    }

    private fun countFps(now: Long) {
        frameCount++
        if (fpsWindowStart == 0L) fpsWindowStart = now
        if (now - fpsWindowStart >= 1000) {
            renderFps = frameCount * 1000f / (now - fpsWindowStart)
            frameCount = 0
            fpsWindowStart = now
        }
    }

    // ------------------------------------------------------------------ setup

    private fun setupGl() {
        // The external-OES shader is only for video. If this device lacks the extension the
        // video is skipped, but the rest of the renderer must keep working.
        val exts = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        oesSupported = exts.contains("GL_OES_EGL_image_external_essl3") || exts.contains("GL_OES_EGL_image_external")

        // Each program is created separately: one failing shader must not black out everything.
        pSphere = makeProgramSafe(SHADER_VS, SHADER_SPHERE_FS, arrayOf("uMVP", "uTex", "uUvScale", "uUvOffset", "uDim"), "sphere")
        pScreen = makeProgramSafe(SHADER_VS, SHADER_SCREEN_FS, arrayOf("uMVP", "uTex"), "screen")
        pCursor = makeProgramSafe(SHADER_VS, SHADER_SCREEN_FS, arrayOf("uMVP", "uTex"), "cursor")
        pDistort = makeProgramSafe(SHADER_DISTORT_VS, SHADER_DISTORT_FS, arrayOf("uEye", "uLens", "uAspect", "uZ", "uBrightness"), "distort")
        pScreenOes = if (oesSupported) {
            makeProgramSafe(SHADER_VS, SHADER_OES_FS, arrayOf("uMVP", "uTex", "uTexMatrix", "uUvScale", "uUvOffset", "uFlip"), "screen-oes")
        } else {
            0
        }
        pSphereOes = pScreenOes
        if (pSphere == 0 || pScreen == 0 || pDistort == 0 || pCursor == 0) {
            throw RuntimeException("Core shaders failed (sphere=$pSphere screen=$pScreen distort=$pDistort cursor=$pCursor)")
        }

        // Sphere (radius 50, equirectangular uv)
        val cols = 64
        val rows = 32
        val R = 50f
        val data = FloatArray((cols + 1) * (rows + 1) * 5)
        var p = 0
        for (r in 0..rows) {
            val v = r / rows.toFloat()
            val phi = ((0.5f - v) * PI).toFloat()
            for (c in 0..cols) {
                val u = c / cols.toFloat()
                val theta = ((u - 0.5f) * 2.0 * PI).toFloat()
                val x = cos(phi) * sin(theta)
                val y = sin(phi)
                val z = -cos(phi) * cos(theta)
                data[p++] = x * R; data[p++] = y * R; data[p++] = z * R; data[p++] = u; data[p++] = v
            }
        }
        val idx = ShortArray(rows * cols * 6)
        var k = 0
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val i00 = r * (cols + 1) + c
                val i01 = i00 + 1
                val i10 = i00 + cols + 1
                val i11 = i10 + 1
                idx[k++] = i00.toShort(); idx[k++] = i10.toShort(); idx[k++] = i01.toShort()
                idx[k++] = i01.toShort(); idx[k++] = i10.toShort(); idx[k++] = i11.toShort()
            }
        }
        sphereIndexCount = idx.size
        sphereVbo = GlUtil.newBuffer(); GlUtil.uploadFloatBuffer(sphereVbo, data)
        sphereIbo = GlUtil.newBuffer(); GlUtil.uploadShortIndices(sphereIbo, idx)

        screenVbo = GlUtil.newBuffer()
        cursorVbo = GlUtil.newBuffer()
        distortVbo = GlUtil.newBuffer()
        GlUtil.uploadFloatBuffer(distortVbo, floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))

        // Textures
        sceneTex = GlUtil.genTexture()
        contentTex = GlUtil.genTexture()
        overlayTex = GlUtil.genTexture()
        browserTex = GlUtil.genTexture()
        cursorTex = GlUtil.genTexture()
        dwellTex = GlUtil.genTexture()
        videoTex = GlUtil.genTexture()
        browserTexW = 0; browserTexH = 0
        sceneLoadedId = ""
        sceneRequested = ""
        browserFrameSeen = false

        // Scene texture defaults (filled in when a scene is uploaded)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 16, 8, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        // clear to dark blue so the first frame is not garbage (and not pure black)
        val clear = java.nio.ByteBuffer.allocateDirect(16 * 8 * 4).also { it.put(0, 0x4A.toByte()); it.put(1, 0x3A.toByte()); it.put(2, 0x2A.toByte()); it.put(3, 0xFF.toByte()) }
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 16, 8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, clear)

        for (t in intArrayOf(contentTex, overlayTex, browserTex, cursorTex, dwellTex)) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 2, 2, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        // Cursor + dwell textures
        uploadSimpleBitmap(cursorTex, makeCursorBitmap())
        lastDwellDrawn = -1f
        uploadSimpleBitmap(dwellTex, makeDwellBitmap(0f))

        // Video SurfaceTexture for ExoPlayer
        val st = SurfaceTexture(videoTex)
        cursorSt = st
        try {
            delegate?.onVideoSurface(st)
        } catch (e: Throwable) {
            Log.w(TAG, "video surface attach failed", e)
        }

        contentDirty = false
        pendingContent = null
        overlayDirty = false
        pendingOverlay = null
        // Textures are empty after (re)creation; the session re-sends its bitmaps and the scene.
        try {
            delegate?.onGlReady()
        } catch (e: Throwable) {
            Log.w(TAG, "onGlReady failed", e)
        }
    }

    private fun makeProgramSafe(vs: String, fs: String, uniforms: Array<String>, what: String): Int {
        return try {
            val id = makeProgram(vs, fs, uniforms)
            Log.i(TAG, "Shader ok: $what")
            id
        } catch (e: Throwable) {
            Log.e(TAG, "Shader failed: $what", e)
            0
        }
    }

    private fun makeProgram(vs: String, fs: String, uniforms: Array<String>): Int {
        val id = GlUtil.link(vs, fs)
        val locs = HashMap<String, Int>()
        for (u in uniforms) locs[u] = GLES30.glGetUniformLocation(id, u)
        programs[id] = locs
        return id
    }

    private val programs = HashMap<Int, HashMap<String, Int>>()
    private fun loc(prog: Int, name: String): Int = programs[prog]?.get(name) ?: -1

    private fun setupEyeTargets() {
        if (eyeTex[0] != 0) {
            GLES30.glDeleteTextures(2, eyeTex, 0)
            GLES30.glDeleteFramebuffers(2, fbo, 0)
            eyeTex = IntArray(2)
            fbo = IntArray(2)
        }
        GLES30.glGenTextures(2, eyeTex, 0)
        GLES30.glGenFramebuffers(2, fbo, 0)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeTex[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, eyeW, eyeH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, eyeTex[i], 0)
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) Log.e(TAG, "FBO incomplete: 0x${Integer.toHexString(status)}")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    // ------------------------------------------------------------------ cursor textures

    private fun makeCursorBitmap(): Bitmap {
        val s = 128
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 11f
        p.color = 0x99000000.toInt()
        c.drawCircle(64f, 64f, 40f, p)
        p.strokeWidth = 6f
        p.color = 0xFFFFFFFF.toInt()
        c.drawCircle(64f, 64f, 40f, p)
        p.style = Paint.Style.FILL
        p.color = 0x55FFFFFF
        c.drawCircle(64f, 64f, 22f, p)
        p.color = 0xFFFFFFFF.toInt()
        c.drawCircle(64f, 64f, 9f, p)
        return bmp
    }

    private fun makeDwellBitmap(fraction: Float): Bitmap {
        val s = 128
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 9f
        p.color = 0x44FFFFFF
        c.drawCircle(64f, 64f, 52f, p)
        p.color = 0xFFFFD54A.toInt()
        c.drawArc(56f - 52f, 56f - 52f, 112f, 112f, -90f, (360f * fraction.coerceIn(0f, 1f)), false, p)
        return bmp
    }

    private fun uploadSimpleBitmap(tex: Int, bmp: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    // ------------------------------------------------------------------ uploads during draw

    private fun uploadPending() {
        // scene
        val sb = pendingSceneBitmap
        if (sb != null) {
            pendingSceneBitmap = null
            val id = pendingSceneId ?: ""
            try {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, sb, 0)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                sceneLoadedId = id
                if (sceneRequested == id) sceneRequested = ""
            } catch (e: Exception) {
                Log.w(TAG, "scene upload failed", e)
            } finally {
                sb.recycle()
            }
        }

        if (contentDirty && pendingContent != null) {
            val bmp = pendingContent!!
            pendingContent = null
            contentDirty = false
            try {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, contentTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            } catch (e: Exception) {
                Log.w(TAG, "content upload failed", e)
            }
        }

        if (overlayDirty && pendingOverlay != null) {
            val bmp = pendingOverlay!!
            pendingOverlay = null
            overlayDirty = false
            try {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, overlayTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            } catch (e: Exception) {
                Log.w(TAG, "overlay upload failed", e)
            }
        }

        if (contentKind == CONTENT_BROWSER) {
            val img = delegate?.acquireBrowserFrame()
            if (img != null) {
                try {
                    uploadImage(img)
                    browserFrameSeen = true
                } catch (e: Exception) {
                    Log.w(TAG, "browser frame upload failed", e)
                } finally {
                    try {
                        img.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        if (screenVboDirty) {
            screenVboDirty = false
            GlUtil.uploadFloatBuffer(screenVbo, mesh.vertices)
        }

        if (Math.abs(cursorDwell - lastDwellDrawn) > 0.02f) {
            lastDwellDrawn = cursorDwell
            uploadSimpleBitmap(dwellTex, makeDwellBitmap(cursorDwell))
        }
    }

    private fun uploadImage(img: Image) {
        val w = img.width
        val h = img.height
        val plane = img.planes[0]
        val buf = plane.buffer
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, browserTex)
        if (w != browserTexW || h != browserTexH) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            browserTexW = w
            browserTexH = h
        }
        val rowLen = plane.rowStride / plane.pixelStride
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rowLen)
        buf.position(0)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    // ------------------------------------------------------------------ drawing

    private fun drawFrame(now: Long) {
        val strength = prefs.lensDistortion
        val k1 = 0.30f * strength
        val k2 = 0.25f * strength
        val z = 1f + k1 + k2
        val tanHalfBase = tan(Math.toRadians(40.0)).toFloat()
        val aspect = eyeW.toFloat() / eyeH.toFloat()
        val fovY = Math.toDegrees(2.0 * atan((tanHalfBase * z).toDouble())).toFloat()

        val headView = head.view()
        System.arraycopy(headView, 0, view, 0, 16)
        val ipd = prefs.ipdMm / 1000f

        val sceneDim = (1f - 0.88f * prefs.sceneDim).coerceIn(0.08f, 1f)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glViewport(0, 0, eyeW, eyeH)

        for (eye in 0..1) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[eye])
            GLES30.glViewport(0, 0, eyeW, eyeH)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            Matrix.perspectiveM(proj, 0, fovY, aspect, 0.05f, 150f)
            // left eye sits at -ipd/2 (eye space), right eye at +ipd/2
            val dx = if (eye == 0) ipd / 2f else -ipd / 2f
            Matrix.translateM(eyeView, 0, view, 0, dx, 0f, 0f)
            Matrix.multiplyMM(mvp, 0, proj, 0, eyeView, 0)

            // 1) 360 scene
            drawSphere(pSphere, mvp, sceneTex, 1f, 1f, 0f, 0f, sceneDim, 0f)

            // 2) main content
            when (contentKind) {
                CONTENT_VIDEO_180 -> if (pSphereOes != 0) drawSphere(
                    pSphereOes, mvp, videoTex, 2f, 1f, -0.5f, 0f, 1f, 0f
                )
                CONTENT_VIDEO_360 -> if (pSphereOes != 0) drawSphere(
                    pSphereOes, mvp, videoTex, 1f, 1f, 0f, 0f, 1f, 0f
                )
                else -> {
                    Matrix.setIdentityM(tmp, 0)
                    Matrix.translateM(tmp, 0, 0f, 0f, -mesh.distance)
                    val mm = FloatArray(16)
                    Matrix.multiplyMM(mm, 0, eyeView, 0, tmp, 0)
                    Matrix.multiplyMM(mvp, 0, proj, 0, mm, 0)
                    when (contentKind) {
                        CONTENT_VIDEO, CONTENT_VIDEO_SBS -> {
                            if (pScreenOes != 0) {
                                val off = if (videoSbs && eye == 1) 0.5f else 0f
                                val sx = if (videoSbs) 0.5f else 1f
                                drawScreen(pScreenOes, mvp, videoTex, sx, 1f, off, 0f, 1f, videoFlip)
                            }
                        }
                        CONTENT_BROWSER -> drawScreen(pScreen, mvp, browserTex, 1f, 1f, 0f, 0f, 1f, false)
                        else -> drawScreen(pScreen, mvp, contentTex, 1f, 1f, 0f, 0f, 1f, false)
                    }
                    if (overlayVisible) {
                        GLES30.glEnable(GLES30.GL_BLEND)
                        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                        drawScreen(pScreen, mvp, overlayTex, 1f, 1f, 0f, 0f, 1f, false)
                        GLES30.glDisable(GLES30.GL_BLEND)
                    }
                }
            }

            // 3) overlay on top of the sphere video (player OSD in 180/360 modes)
            if ((contentKind == CONTENT_VIDEO_180 || contentKind == CONTENT_VIDEO_360) && overlayVisible) {
                Matrix.setIdentityM(tmp, 0)
                Matrix.translateM(tmp, 0, 0f, 0f, -mesh.distance)
                val mm = FloatArray(16)
                Matrix.multiplyMM(mm, 0, eyeView, 0, tmp, 0)
                Matrix.multiplyMM(mvp, 0, proj, 0, mm, 0)
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                drawScreen(pScreen, mvp, overlayTex, 1f, 1f, 0f, 0f, 1f, false)
                GLES30.glDisable(GLES30.GL_BLEND)
            }

            // 4) cursor
            if (cursorVisible) {
                drawCursor(proj, eyeView)
            }
        }

        // ---------- pass 2: lens distortion + brightness to the screen ----------
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewW, viewH)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(pDistort)
        GLES30.glUniform2f(loc(pDistort, "uLens"), k1, k2)
        GLES30.glUniform1f(loc(pDistort, "uAspect"), aspect)
        GLES30.glUniform1f(loc(pDistort, "uZ"), z)
        GLES30.glUniform1f(loc(pDistort, "uBrightness"), prefs.brightness)
        GLES30.glUniform1i(loc(pDistort, "uEye"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, distortVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDisableVertexAttribArray(1)
        for (eye in 0..1) {
            GLES30.glViewport(if (eye == 0) 0 else eyeW, 0, eyeW, eyeH)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eyeTex[eye])
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glUseProgram(0)
    }

    private fun drawSphere(
        prog: Int, mvpIn: FloatArray, tex: Int, sx: Float, sy: Float, ox: Float, oy: Float, dim: Float, flip: Float
    ) {
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(loc(prog, "uMVP"), 1, false, mvpIn, 0)
        GLES30.glUniform2f(loc(prog, "uUvScale"), sx, sy)
        GLES30.glUniform2f(loc(prog, "uUvOffset"), ox, oy)
        if (prog == pSphere) {
            GLES30.glUniform1f(loc(prog, "uDim"), dim)
        } else {
            GLES30.glUniformMatrix4fv(loc(prog, "uTexMatrix"), 1, false, videoMatrix, 0)
            GLES30.glUniform1f(loc(prog, "uFlip"), flip)
            // dim unused in OES shader
        }
        bindTex(prog, tex, prog == pSphereOes)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sphereVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, sphereIbo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, sphereIndexCount, GLES30.GL_UNSIGNED_SHORT, 0)
    }

    private fun drawScreen(
        prog: Int, mvpIn: FloatArray, tex: Int, sx: Float, sy: Float, ox: Float, oy: Float, unused: Float, flip: Boolean
    ) {
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(loc(prog, "uMVP"), 1, false, mvpIn, 0)
        val isOes = prog == pScreenOes
        if (isOes) {
            GLES30.glUniform2f(loc(prog, "uUvScale"), sx, sy)
            GLES30.glUniform2f(loc(prog, "uUvOffset"), ox, oy)
            GLES30.glUniformMatrix4fv(loc(prog, "uTexMatrix"), 1, false, videoMatrix, 0)
            GLES30.glUniform1f(loc(prog, "uFlip"), if (flip) 1f else 0f)
        }
        bindTex(prog, tex, isOes)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, screenVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, (mesh.cols + 1) * 2)
    }

    private fun bindTex(prog: Int, tex: Int, oes: Boolean) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        if (oes) {
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        } else {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        }
        GLES30.glUniform1i(loc(prog, "uTex"), 0)
    }

    private fun drawCursor(projIn: FloatArray, eyeViewIn: FloatArray) {
        val wp = mesh.worldPoint(cursorU, cursorV)
        val dist = (wp[2] + mesh.distance).coerceAtLeast(0.2f)
        val half = (0.0115f * dist + 0.006f).coerceIn(0.015f, 0.09f)
        val r = head.rightWorld()
        val u = head.upWorld()
        // small offset toward the viewer so the cursor never z-fights with the screen
        val f = head.forwardWorld()
        val cx = wp[0] - f[0] * 0.05f
        val cy = wp[1] - f[1] * 0.05f
        val cz = wp[2] - f[2] * 0.05f + 0.03f

        fun setQuad(scale: Float) {
            val h = half * scale
            // TL, BL, TR, BR (triangle strip) with top-down texture coordinates
            var i = 0
            cursorVerts[i++] = cx - r[0] * h + u[0] * h; cursorVerts[i++] = cy - r[1] * h + u[1] * h; cursorVerts[i++] = cz - r[2] * h + u[2] * h; cursorVerts[i++] = 0f; cursorVerts[i++] = 0f
            cursorVerts[i++] = cx - r[0] * h - u[0] * h; cursorVerts[i++] = cy - r[1] * h - u[1] * h; cursorVerts[i++] = cz - r[2] * h - u[2] * h; cursorVerts[i++] = 0f; cursorVerts[i++] = 1f
            cursorVerts[i++] = cx + r[0] * h + u[0] * h; cursorVerts[i++] = cy + r[1] * h + u[1] * h; cursorVerts[i++] = cz + r[2] * h + u[2] * h; cursorVerts[i++] = 1f; cursorVerts[i++] = 0f
            cursorVerts[i++] = cx + r[0] * h - u[0] * h; cursorVerts[i++] = cy + r[1] * h - u[1] * h; cursorVerts[i++] = cz + r[2] * h - u[2] * h; cursorVerts[i++] = 1f; cursorVerts[i++] = 1f
        }

        GLES30.glUseProgram(pCursor)
        GLES30.glUniform1i(loc(pCursor, "uTex"), 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cursorVbo)

        setQuad(1f)
        GlUtil.uploadFloatBuffer(cursorVbo, cursorVerts)
        drawCursorWith(eyeViewIn, cursorTex)

        if (cursorDwell > 0.01f) {
            setQuad(1.45f)
            GlUtil.uploadFloatBuffer(cursorVbo, cursorVerts)
            drawCursorWith(eyeViewIn, dwellTex)
        }
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawCursorWith(eyeViewIn: FloatArray, tex: Int) {
        val m = FloatArray(16)
        Matrix.multiplyMM(m, 0, proj, 0, eyeViewIn, 0)
        GLES30.glUniformMatrix4fv(loc(pCursor, "uMVP"), 1, false, m, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        ioExecutor.shutdownNow()
        try {
            cursorSt?.release()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "VRBoxRenderer"

        const val CONTENT_UI = 0
        const val CONTENT_VIDEO = 1
        const val CONTENT_VIDEO_SBS = 2
        const val CONTENT_BROWSER = 3
        const val CONTENT_VIDEO_180 = 4
        const val CONTENT_VIDEO_360 = 5

        private const val SHADER_VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;
uniform mat4 uMVP;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = uMVP * vec4(aPos, 1.0);
}
"""

        private const val SHADER_SPHERE_FS = """#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform vec2 uUvScale;
uniform vec2 uUvOffset;
uniform float uDim;
in vec2 vUv;
out vec4 fragColor;
void main() {
    vec2 uv = vUv * uUvScale + uUvOffset;
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    fragColor = vec4(texture(uTex, uv).rgb * uDim, 1.0);
}
"""

        private const val SHADER_SCREEN_FS = """#version 300 es
precision highp float;
uniform sampler2D uTex;
in vec2 vUv;
out vec4 fragColor;
void main() {
    fragColor = texture(uTex, vUv);
}
"""

        private const val SHADER_OES_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : enable
precision highp float;
#ifdef GL_OES_EGL_image_external_essl3
uniform samplerExternalOES uTex;
#else
uniform sampler2D uTex;
#endif
uniform mat4 uTexMatrix;
uniform vec2 uUvScale;
uniform vec2 uUvOffset;
uniform float uFlip;
in vec2 vUv;
out vec4 fragColor;
void main() {
    vec2 uv = vUv * uUvScale + uUvOffset;
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    vec2 t = vec2(uv.x, 1.0 - uv.y);
    if (uFlip > 0.5) t.y = 1.0 - t.y;
    vec2 st = (uTexMatrix * vec4(t, 0.0, 1.0)).xy;
    fragColor = vec4(texture(uTex, st).rgb, 1.0);
}
"""

        private const val SHADER_DISTORT_VS = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val SHADER_DISTORT_FS = """#version 300 es
precision highp float;
uniform sampler2D uEye;
uniform vec2 uLens;
uniform float uAspect;
uniform float uZ;
uniform float uBrightness;
in vec2 vUv;
out vec4 fragColor;
void main() {
    vec2 p = vec2((vUv.x - 0.5) * uAspect, vUv.y - 0.5);
    float maxR2 = 0.25 * (uAspect * uAspect + 1.0);
    float rn2 = dot(p, p) / maxR2;
    float k = 1.0 + uLens.x * rn2 + uLens.y * rn2 * rn2;
    vec2 q = p * (k / uZ);
    vec2 uv = vec2(0.5 + q.x / uAspect, 0.5 + q.y);
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
    } else {
        fragColor = vec4(texture(uEye, uv).rgb * uBrightness, 1.0);
    }
}
"""
    }
}
