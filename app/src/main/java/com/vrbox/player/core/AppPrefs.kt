package com.vrbox.player.core

import android.content.Context
import android.content.SharedPreferences
import com.vrbox.player.vr.WindowLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * All user settings and persistent state live here.
 * Every setter writes through immediately, so VR mode can be killed at any time.
 */
class AppPrefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("vrbox_prefs", Context.MODE_PRIVATE)
    private val resumeSp: SharedPreferences =
        context.applicationContext.getSharedPreferences("vrbox_resume", Context.MODE_PRIVATE)

    // ---- VR optics ----
    /** 0..1 lens distortion correction strength. */
    var lensDistortion: Float
        get() = sp.getFloat("lens", 0.40f)
        set(v) = sp.edit().putFloat("lens", v.coerceIn(0f, 1f)).apply()

    /** Eye distance (inter-pupillary distance) in millimetres. */
    var ipdMm: Float
        get() = sp.getFloat("ipd", 63f)
        set(v) = sp.edit().putFloat("ipd", v.coerceIn(52f, 76f)).apply()

    /** Floating screen width in metres. */
    var screenSizeM: Float
        get() = sp.getFloat("screen_w", 1.8f)
        set(v) = sp.edit().putFloat("screen_w", v.coerceIn(0.8f, 3.8f)).apply()

    /** Distance from the viewer to the floating screen in metres. */
    var screenDistanceM: Float
        get() = sp.getFloat("screen_d", 2.6f)
        set(v) = sp.edit().putFloat("screen_d", v.coerceIn(1.0f, 5.5f)).apply()

    /** 0..1 screen curvature. */
    var screenCurve: Float
        get() = sp.getFloat("screen_curve", 0.25f)
        set(v) = sp.edit().putFloat("screen_curve", v.coerceIn(0f, 1f)).apply()

    /** 0.3..1.0 global brightness. */
    var brightness: Float
        get() = sp.getFloat("brightness", 1f)
        set(v) = sp.edit().putFloat("brightness", v.coerceIn(0.3f, 1f)).apply()

    /** 0..1 how much the 360 scene is dimmed behind the screen. */
    var sceneDim: Float
        get() = sp.getFloat("scene_dim", 0.15f)
        set(v) = sp.edit().putFloat("scene_dim", v.coerceIn(0f, 1f)).apply()

    // ---- hands ----
    /** 0.4..2.0 cursor reach multiplier (camera image range → ray cone). */
    var handRange: Float
        get() = sp.getFloat("hand_range", 1f)
        set(v) = sp.edit().putFloat("hand_range", v.coerceIn(0.4f, 2.2f)).apply()

    /** 0.4..2.0 cursor speed multiplier. */
    var handSensitivity: Float
        get() = sp.getFloat("hand_sens", 1f)
        set(v) = sp.edit().putFloat("hand_sens", v.coerceIn(0.4f, 2.2f)).apply()

    /** 0..1 cursor smoothing (1 = very smooth, slow; 0 = raw). */
    var handSmoothing: Float
        get() = sp.getFloat("hand_smooth", 0.55f)
        set(v) = sp.edit().putFloat("hand_smooth", v.coerceIn(0f, 1f)).apply()

    /** true = the user controls with the left hand. */
    var leftHanded: Boolean
        get() = sp.getBoolean("left_handed", false)
        set(v) = sp.edit().putBoolean("left_handed", v).apply()

    /** Camera frames per second sent to MediaPipe (15, 20 or 30). */
    var camFps: Int
        get() = sp.getInt("cam_fps", 20)
        set(v) = sp.edit().putInt("cam_fps", v.coerceIn(10, 30)).apply()

    /** Gaze fallback: look at a button for 2 seconds. */
    var gazeFallback: Boolean
        get() = sp.getBoolean("gaze_fallback", true)
        set(v) = sp.edit().putBoolean("gaze", v).apply()

    var soundFeedback: Boolean
        get() = sp.getBoolean("sound", true)
        set(v) = sp.edit().putBoolean("sound", v).apply()

    var showFps: Boolean
        get() = sp.getBoolean("show_fps", true)
        set(v) = sp.edit().putBoolean("show_fps", v).apply()

    /** Whether the "VR box needs a camera opening" notice has been shown. */
    var cameraNoticeShown: Boolean
        get() = sp.getBoolean("camera_notice", false)
        set(v) = sp.edit().putBoolean("camera_notice", v).apply()

    // ---- multi-screen windows ----
    /** How many floating windows are open (1..3). */
    var windowCount: Int
        get() = sp.getInt("win_count", 1).coerceIn(1, MAX_WINDOWS)
        set(v) = sp.edit().putInt("win_count", v.coerceIn(1, MAX_WINDOWS)).apply()

    /** Position / size of each window. Missing entries fall back to presets. */
    fun windowLayouts(): List<WindowLayout> {
        val defaults = defaultLayouts()
        val out = ArrayList<WindowLayout>()
        out.addAll(defaults)
        try {
            val raw = sp.getString("win_layouts", null)
            if (raw != null) {
                val arr = JSONArray(raw)
                for (i in 0 until minOf(arr.length(), MAX_WINDOWS)) {
                    val o = arr.getJSONObject(i)
                    out[i] = WindowLayout(
                        yawDeg = o.optDouble("yaw", defaults[i].yawDeg.toDouble()).toFloat(),
                        yOffsetM = o.optDouble("y", defaults[i].yOffsetM.toDouble()).toFloat(),
                        sizeM = o.optDouble("size", defaults[i].sizeM.toDouble()).toFloat(),
                        distanceM = o.optDouble("dist", defaults[i].distanceM.toDouble()).toFloat()
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun setWindowLayouts(list: List<WindowLayout>) {
        val arr = JSONArray()
        for (i in 0 until minOf(list.size, MAX_WINDOWS)) {
            val l = list[i]
            arr.put(
                JSONObject()
                    .put("yaw", l.yawDeg.toDouble())
                    .put("y", l.yOffsetM.toDouble())
                    .put("size", l.sizeM.toDouble())
                    .put("dist", l.distanceM.toDouble())
            )
        }
        sp.edit().putString("win_layouts", arr.toString()).apply()
    }

    /** Presets for 1, 2 and 3 screens. Slot 0 follows the screen size / distance settings. */
    fun defaultLayouts(): List<WindowLayout> {
        val main = WindowLayout(0f, 0f, screenSizeM, screenDistanceM)
        val side = WindowLayout(34f, 0f, 1.3f, 2.5f)
        val left = WindowLayout(-34f, 0f, 1.3f, 2.5f)
        return listOf(main, side, left)
    }

    // ---- content ----
    /** Built-in scene id, or [CUSTOM_BACKGROUND_ID] when a phone picture is the background. */
    var sceneId: String
        get() = sp.getString("scene_id", "cozy_theater") ?: "cozy_theater"
        set(v) = sp.edit().putString("scene_id", v).apply()

    /** Content URI (as text) of the user's own background picture. */
    var customBgUri: String?
        get() = sp.getString("custom_bg_uri", null)
        set(v) = sp.edit().putString("custom_bg_uri", v).apply()

    /** 0 = 2D, 1 = 3D side-by-side, 2 = 180°, 3 = 360°. */
    var videoMode: Int
        get() = sp.getInt("video_mode", 0)
        set(v) = sp.edit().putInt("video_mode", v.coerceIn(0, 3)).apply()

    /** Some devices deliver video textures upside down; this lets the user flip it. */
    var videoFlip: Boolean
        get() = sp.getBoolean("video_flip", false)
        set(v) = sp.edit().putBoolean("video_flip", v).apply()

    // ---- resume positions ----
    fun getResume(videoId: Long): Long = resumeSp.getLong("v_$videoId", 0L)
    fun setResume(videoId: Long, positionMs: Long) {
        resumeSp.edit().putLong("v_$videoId", if (positionMs < 3000L) 0L else positionMs).apply()
    }

    // ---- browser state ----
    var bookmarks: List<Bookmark>
        get() = parseBookmarks(sp.getString("bookmarks", "[]") ?: "[]")
        set(v) = sp.edit().putString("bookmarks", toJson(v)).apply()

    var history: List<Bookmark>
        get() = parseBookmarks(sp.getString("history", "[]") ?: "[]")
        set(v) = sp.edit().putString("history", toJson(v.take(60))).apply()

    private fun parseBookmarks(json: String): List<Bookmark> {
        val out = ArrayList<Bookmark>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Bookmark(o.optString("t"), o.optString("u")))
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun toJson(list: List<Bookmark>): String {
        val arr = JSONArray()
        for (b in list) arr.put(JSONObject().put("t", b.title).put("u", b.url))
        return arr.toString()
    }
}

data class Bookmark(val title: String, val url: String)

const val CUSTOM_BACKGROUND_ID = "__custom__"
const val MAX_WINDOWS = 3
