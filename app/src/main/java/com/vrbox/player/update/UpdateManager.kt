package com.vrbox.player.update

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

data class UpdateInfo(
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val pageUrl: String
)

/**
 * Checks GitHub Releases for a newer APK and downloads it into the app's own files directory.
 * No storage permission is needed. The caller opens the Android installer with a FileProvider URI.
 *
 * Release convention on GitHub (labibmahmud236-alt/VR-BOX):
 *  - the newest release is the update, its tag is the version (for example `v1.1.0`);
 *  - the APK asset name ends with `.apk`;
 *  - the release body is shown to the user as "What's new".
 */
class UpdateManager(private val context: Context) {

    /** Returns the newest release when it has a version tag and an APK asset, else null. */
    fun fetchLatest(): UpdateInfo? {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 15000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "VRBoxPlayer")
            }
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(text)
            if (o.optBoolean("draft", false) || o.optBoolean("prerelease", false)) return null
            val tag = o.optString("tag_name", "").ifEmpty { o.optString("name", "") }
            val version = versionFromTag(tag) ?: return null
            val assets = o.optJSONArray("assets") ?: return null
            var apkUrl = ""
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = a.optString("browser_download_url", "")
                    apkSize = a.optLong("size", 0L)
                    break
                }
            }
            if (apkUrl.isEmpty()) return null
            return UpdateInfo(version, o.optString("body", ""), apkUrl, apkSize, o.optString("html_url", ""))
        } catch (_: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Downloads the APK to `Android/data/<package>/files/Download/updates/`.
     * Returns the finished file, or null on error or cancel.
     */
    fun downloadApk(info: UpdateInfo, onProgress: (Float) -> Unit, cancel: AtomicBoolean): File? {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(baseDir, "updates").apply { mkdirs() }
        val part = File(dir, "update-${info.versionName}.apk.part")
        val out = File(dir, "update-${info.versionName}.apk")
        var conn: HttpURLConnection? = null
        try {
            // Remove older update files so the directory never fills up.
            dir.listFiles()?.forEach { f ->
                if (f.name != part.name && f.name != out.name) {
                    try {
                        f.delete()
                    } catch (_: Exception) {
                    }
                }
            }
            if (part.exists()) part.delete()
            conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "VRBoxPlayer")
                setRequestProperty("Accept", "application/octet-stream")
            }
            if (conn.responseCode != 200) return null
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.apkSize
            conn.inputStream.use { input ->
                FileOutputStream(part).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        if (cancel.get()) {
                            fossafe(fos, part)
                            return null
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        fos.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(done.toFloat() / total.toFloat())
                            }
                        }
                    }
                }
            }
            if (part.length() <= 0) {
                part.delete()
                return null
            }
            if (info.apkSize > 0 && part.length() != info.apkSize) {
                // Truncated download: never hand a broken file to the installer.
                part.delete()
                return null
            }
            if (out.exists()) out.delete()
            if (!part.renameTo(out)) {
                part.delete()
                return null
            }
            onProgress(1f)
            return out
        } catch (_: Exception) {
            try {
                part.delete()
            } catch (_: Exception) {
            }
            return null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fossafe(fos: FileOutputStream, part: File) {
        try {
            fos.close()
        } catch (_: Exception) {
        }
        try {
            part.delete()
        } catch (_: Exception) {
        }
    }

    companion object {
        const val REPO = "labibmahmud236-alt/VR-BOX"
        const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"

        /** "v1.2.3" or "release-1.2.3" -> "1.2.3". */
        fun versionFromTag(tag: String): String? {
            val m = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(tag) ?: return null
            return "${m.groupValues[1]}.${m.groupValues[2]}.${m.groupValues[3]}"
        }

        /** True when [remote] is a newer major.minor.patch version than [local]. */
        fun isNewer(remote: String, local: String): Boolean {
            val a = parse(remote) ?: return false
            val b = parse(local) ?: return false
            for (i in 0..2) {
                if (a[i] != b[i]) return a[i] > b[i]
            }
            return false
        }

        private fun parse(v: String): IntArray? {
            val m = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(v) ?: return null
            return intArrayOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
    }
}
