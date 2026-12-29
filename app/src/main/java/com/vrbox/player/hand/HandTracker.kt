package com.vrbox.player.hand

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.ErrorListener
import com.google.mediapipe.tasks.core.OutputHandler
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.Executors

/** One processed camera frame. Coordinates are normalised (0..1) in the upright camera image. */
class HandObservation(
    val timeMs: Long,
    val found: Boolean,
    /** Smoothed index fingertip. */
    val indexX: Float,
    val indexY: Float,
    /** Raw index fingertip of this frame. */
    val rawIndexX: Float,
    val rawIndexY: Float,
    /** Distance thumb tip to index tip divided by palm length. Small = touching. */
    val pinchRatio: Float,
    val palmOpen: Boolean,
    val fist: Boolean,
    /** Index + middle finger extended, ring + little finger folded (scroll gesture). */
    val twoFinger: Boolean,
    /** 0 = user's left hand, 1 = user's right hand. */
    val handedness: Int,
    /** 21 landmarks x, y (normalised), empty when no hand. */
    val landmarks: FloatArray
)

/**
 * Rear-camera hand tracking with MediaPipe Hand Landmarker (on-device, LIVE_STREAM mode).
 *
 * The analyzer runs on its own background thread. CameraX delivers RGBA frames, which are
 * copied into a Bitmap, handed to MediaPipe, and never touch the GL thread.
 */
class HandTracker(private val context: Context) {

    interface Listener {
        fun onObservation(obs: HandObservation)
    }

    var listener: Listener? = null

    @Volatile var targetFps: Int = 20
    @Volatile var preferLeftHand: Boolean = false
    @Volatile var smoothing: Float = 0.55f

    @Volatile var latest: HandObservation? = null
    @Volatile var trackingFps: Float = 0f
    @Volatile var running: Boolean = false

    private val analysisExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vrbox-hand").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var cameraProvider: ProcessCameraProvider? = null
    private var landmarker: HandLandmarker? = null

    @Volatile private var busy = false
    private var lastSubmit = 0L
    private var lastInitTry = 0L
    private var fpsWindowStart = 0L
    private var fpsCount = 0

    private var smoothX = 0.5f
    private var smoothY = 0.5f
    private var hasSmooth = false
    private var lastSmoothedTime = 0L

    private val analyzer = ImageAnalysis.Analyzer { proxy ->
        try {
            if (!running) return@Analyzer
            val now = SystemClock.uptimeMillis()
            val lm = landmarker
            if (lm == null) {
                if (now - lastInitTry > 1500) {
                    lastInitTry = now
                    ensureLandmarker()
                }
                return@Analyzer
            }
            if (busy) {
                if (now - lastSubmit > 700) busy = false else return@Analyzer
            }
            val fps = targetFps.coerceIn(5, 30)
            if (now - lastSubmit < 1000L / fps) return@Analyzer

            val bmp = toBitmap(proxy) ?: return@Analyzer
            busy = true
            lastSubmit = now
            val mpImage = BitmapImageBuilder(bmp).build()
            lm.detectAsync(mpImage, now)
        } catch (e: Exception) {
            busy = false
            Log.w(TAG, "analyze failed", e)
        } finally {
            try {
                proxy.close()
            } catch (_: Exception) {
            }
        }
    }

    fun start(owner: LifecycleOwner, previewView: PreviewView? = null, rotation: Int = Surface.ROTATION_0) {
        if (running) return
        running = true
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setTargetRotation(rotation)
                    .build()
                analysis.setAnalyzer(analysisExecutor, analyzer)

                val preview = previewView?.let { pv ->
                    Preview.Builder().setTargetRotation(rotation).build().also { p ->
                        p.setSurfaceProvider(pv.surfaceProvider)
                    }
                }
                val selector = CameraSelector.Builder()
                    .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                    .build()
                provider.unbindAll()
                if (preview != null) {
                    provider.bindToLifecycle(owner, selector, preview, analysis)
                } else {
                    provider.bindToLifecycle(owner, selector, analysis)
                }
                analysisExecutor.execute { ensureLandmarker() }
            } catch (e: Exception) {
                Log.w(TAG, "camera start failed", e)
                running = false
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Must run on the analysis thread. */
    private fun ensureLandmarker() {
        if (landmarker != null) return
        try {
            val base = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.5f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener(OutputHandler.ResultListener<HandLandmarkerResult, com.google.mediapipe.framework.image.MPImage> { result, _ ->
                    onResult(result)
                })
                .setErrorListener(ErrorListener { e ->
                    busy = false
                    Log.w(TAG, "landmarker error: ${e.message}")
                })
                .build()
            landmarker = HandLandmarker.createFromOptions(context, options)
            Log.i(TAG, "HandLandmarker ready")
        } catch (e: Exception) {
            Log.e(TAG, "HandLandmarker init failed", e)
        }
    }

    /** Called by MediaPipe on its own worker thread. */
    private fun onResult(result: HandLandmarkerResult) {
        busy = false
        val now = SystemClock.uptimeMillis()

        fpsCount++
        if (fpsWindowStart == 0L) fpsWindowStart = now
        if (now - fpsWindowStart >= 1000) {
            trackingFps = fpsCount * 1000f / (now - fpsWindowStart)
            fpsCount = 0
            fpsWindowStart = now
        }

        val hands = result.landmarks()
        val handedness = result.handedness()

        if (hands.isEmpty()) {
            hasSmooth = false
            val obs = HandObservation(
                timeMs = now, found = false,
                indexX = smoothX, indexY = smoothY, rawIndexX = smoothX, rawIndexY = smoothY,
                pinchRatio = 9f, palmOpen = false, fist = false, twoFinger = false, handedness = -1, landmarks = FloatArray(0)
            )
            latest = obs
            listener?.onObservation(obs)
            return
        }

        // Pick the preferred hand, otherwise the first one MediaPipe found.
        var chosen = 0
        var chosenIsRight = true
        for (i in hands.indices) {
            val label = handedness.getOrNull(i)?.firstOrNull()?.categoryName() ?: ""
            // MediaPipe assumes a mirrored (selfie) image. The rear camera is not mirrored, so the
            // labels swap: the user's right hand is labelled "Left".
            val isUserRight = label.equals("Left", ignoreCase = true)
            if (i == 0) chosenIsRight = isUserRight
            if (isUserRight != preferLeftHand) {
                chosen = i
                chosenIsRight = isUserRight
                break
            }
        }

        val pts = hands[chosen]
        val n = pts.size
        val flat = FloatArray(n * 2)
        for (i in 0 until n) {
            flat[i * 2] = pts[i].x()
            flat[i * 2 + 1] = pts[i].y()
        }

        fun dist(a: Int, b: Int): Float {
            val dx = flat[a * 2] - flat[b * 2]
            val dy = flat[a * 2 + 1] - flat[b * 2 + 1]
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }

        val handScale = dist(0, 9).coerceAtLeast(0.001f)
        val pinchRatio = dist(4, 8) / handScale

        // Fingers extended when the tip is clearly farther from the wrist than the PIP joint.
        val tips = intArrayOf(8, 12, 16, 20)
        val pips = intArrayOf(6, 10, 14, 18)
        val ext = BooleanArray(4)
        var extended = 0
        for (k in 0 until 4) {
            ext[k] = dist(tips[k], 0) > dist(pips[k], 0) * 1.12f
            if (ext[k]) extended++
        }
        val thumbExtended = dist(4, 17) > dist(2, 17) * 1.05f && dist(4, 5) > handScale * 0.45f
        val palmOpen = extended >= 4 && thumbExtended
        val fist = extended == 0 && dist(4, 0) < handScale * 1.35f && dist(8, 0) < handScale * 1.25f
        val twoFinger = ext[0] && ext[1] && !ext[2] && !ext[3]

        val rawX = flat[8 * 2]
        val rawY = flat[8 * 2 + 1]

        // Exponential smoothing of the fingertip. Higher "smoothing" setting = slower follow.
        val alpha = 0.9f - 0.68f * smoothing.coerceIn(0f, 1f)
        if (!hasSmooth || now - lastSmoothedTime > 400) {
            smoothX = rawX
            smoothY = rawY
            hasSmooth = true
        } else {
            smoothX += (rawX - smoothX) * alpha
            smoothY += (rawY - smoothY) * alpha
        }
        lastSmoothedTime = now

        val obs = HandObservation(
            timeMs = now,
            found = true,
            indexX = smoothX,
            indexY = smoothY,
            rawIndexX = rawX,
            rawIndexY = rawY,
            pinchRatio = pinchRatio,
            palmOpen = palmOpen,
            fist = fist,
            twoFinger = twoFinger,
            handedness = if (chosenIsRight) 1 else 0,
            landmarks = flat
        )
        latest = obs
        listener?.onObservation(obs)
    }

    private fun toBitmap(proxy: ImageProxy): Bitmap? {
        val img = proxy.image ?: return null
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) return null
        val plane = img.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return null
        }
        try {
            buf.rewind()
            if (pixelStride == 4 && rowStride == w * 4 && buf.remaining() >= w * h * 4) {
                bmp.copyPixelsFromBuffer(buf)
            } else {
                val row = ByteArray(rowStride)
                val pixels = IntArray(w)
                for (y in 0 until h) {
                    val start = y * rowStride
                    if (start >= buf.limit()) break
                    buf.position(start)
                    val len = minOf(rowStride, buf.remaining())
                    buf.get(row, 0, len)
                    for (x in 0 until w) {
                        val o = x * pixelStride
                        if (o + 3 >= row.size) break
                        val r = row[o].toInt() and 0xFF
                        val g = row[o + 1].toInt() and 0xFF
                        val b = row[o + 2].toInt() and 0xFF
                        pixels[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    bmp.setPixels(pixels, 0, w, 0, y, w, 1)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "bitmap copy failed", e)
            return null
        }
        val rot = proxy.imageInfo.rotationDegrees
        return if (rot != 0) {
            try {
                val m = Matrix()
                m.postRotate(rot.toFloat())
                Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
            } catch (_: Exception) {
                bmp
            }
        } else bmp
    }

    /** Stops the camera pipeline. MediaPipe stays initialised for a fast restart. */
    fun stop() {
        running = false
        busy = false
        mainHandler.post {
            try {
                cameraProvider?.unbindAll()
            } catch (_: Exception) {
            }
        }
    }

    /** Stops and releases MediaPipe. */
    fun close() {
        stop()
        analysisExecutor.execute {
            try {
                landmarker?.close()
            } catch (_: Exception) {
            }
            landmarker = null
        }
        analysisExecutor.shutdown()
    }

    companion object {
        private const val TAG = "VRBoxHand"
    }
}
