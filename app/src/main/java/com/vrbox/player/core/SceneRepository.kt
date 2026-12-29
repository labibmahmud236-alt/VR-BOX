package com.vrbox.player.core

import android.content.Context
import org.json.JSONArray

data class SceneInfo(
    val id: String,
    val title: String,
    val file: String,
    val author: String,
    val source: String,
    val license: String
)

/**
 * The 12 bundled 360° equirectangular scenes (4096x2048 JPEG, CC0).
 * Metadata is read from assets/scenes.json.
 */
object SceneRepository {
    const val DEFAULT_ID = "cozy_theater"

    fun load(context: Context): List<SceneInfo> {
        val out = ArrayList<SceneInfo>()
        try {
            val text = context.assets.open("scenes.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    SceneInfo(
                        id = o.getString("id"),
                        title = o.getString("title"),
                        file = o.getString("file"),
                        author = o.optString("author"),
                        source = o.optString("source"),
                        license = o.optString("license")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }
}
