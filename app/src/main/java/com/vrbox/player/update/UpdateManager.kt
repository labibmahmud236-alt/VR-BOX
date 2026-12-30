package com.vrbox.player.update

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
 * The APK is large (~190 MB), so the download uses several parallel HTTP range connections.
 * Each part retries from the byte where it stopped, so a dropped connection does not restart
 * the whole file. If the server does not support ranges, a single resumable stream is used.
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
    fun downloadApk(info: UpdateInfo, onProgress: (Float, Long, Long) -> Unit, cancel: AtomicBoolean): File? {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(baseDir, "updates").apply { mkdirs() }
        val part = File(dir, "update-${info.versionName}.apk.part")
        val out = File(dir, "update-${info.versionName}.apk")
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

            val probe = probe(info.apkUrl)
            val total = probe.total.takeIf { it > 0 } ?: info.apkSize
            val done = AtomicLong(0)
            val lastPct = AtomicInteger(-1)
            val report = { n: Int ->
                val d = done.addAndGet(n.toLong())
                if (total > 0) {
                    val pct = (d * 100 / total).toInt().coerceIn(0, 100)
                    if (lastPct.getAndSet(pct) != pct) onProgress(d.toFloat() / total.toFloat(), d, total)
                }
            }

            var ok = false
            if (probe.ranges && total >= MIN_PARALLEL_BYTES) {
                ok = downloadParallel(info.apkUrl, part, total, report, cancel)
                if (!ok && !cancel.get()) part.delete()
            }
            if (!ok && !cancel.get()) {
                ok = downloadSingle(info.apkUrl, part, total, report, cancel)
            }
            if (!ok) {
                try {
                    part.delete()
                } catch (_: Exception) {
                }
                return null
            }
            if (cancel.get()) {
                try {
                    part.delete()
                } catch (_: Exception) {
                }
                return null
            }
            if (part.length() <= 0) {
                part.delete()
                return null
            }
            if (total > 0 && part.length() != total) {
                // Truncated download: never hand a broken file to the installer.
                part.delete()
                return null
            }
            if (out.exists()) out.delete()
            if (!part.renameTo(out)) {
                part.delete()
                return null
            }
            onProgress(1f, if (total > 0) total else out.length(), if (total > 0) total else out.length())
            return out
        } catch (_: Exception) {
            try {
                part.delete()
            } catch (_: Exception) {
            }
            return null
        }
    }

    private data class Probe(val total: Long, val ranges: Boolean)

    /** Asks the server for one byte to learn the file size and whether range requests work. */
    private fun probe(url: String): Probe {
        var conn: HttpURLConnection? = null
        try {
            conn = openConn(url, "bytes=0-0")
            val code = conn.responseCode
            if (code == 206) {
                val range = conn.getHeaderField("Content-Range") ?: ""
                val total = Regex("/(\\d+)").find(range)?.groupValues?.get(1)?.toLongOrNull()
                    ?: conn.contentLengthLong.takeIf { it > 0 }
                    ?: -1L
                return Probe(total, true)
            }
            if (code == 200) {
                return Probe(conn.contentLengthLong.takeIf { it > 0 } ?: -1L, false)
            }
        } catch (_: Exception) {
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
        return Probe(-1L, false)
    }

    /** Splits the file into equal byte ranges and downloads them at the same time. */
    private fun downloadParallel(
        url: String,
        part: File,
        total: Long,
        report: (Int) -> Unit,
        cancel: AtomicBoolean
    ): Boolean {
        val n = THREADS.coerceAtMost(((total + MIN_CHUNK_BYTES - 1) / MIN_CHUNK_BYTES).toInt().coerceAtLeast(1))
        val chunk = (total + n - 1) / n
        val stop = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val threads = ArrayList<Thread>(n)
        for (i in 0 until n) {
            val start = i * chunk
            val end = ((i + 1) * chunk - 1).coerceAtMost(total - 1)
            val t = Thread({
                val ok = downloadRange(url, part, start, end, report, cancel, stop)
                if (!ok) {
                    failed.set(true)
                    // A dead part makes the other parts stop early.
                    stop.set(true)
                }
            }, "update-part-$i")
            t.isDaemon = true
            threads.add(t)
        }
        threads.forEach { it.start() }
        threads.forEach {
            try {
                it.join()
            } catch (_: InterruptedException) {
            }
        }
        if (failed.get() || cancel.get()) return false
        return part.length() == total
    }

    /** Downloads one byte range of the file, retrying from the last written byte. */
    private fun downloadRange(
        url: String,
        part: File,
        start: Long,
        end: Long,
        report: (Int) -> Unit,
        cancel: AtomicBoolean,
        stop: AtomicBoolean
    ): Boolean {
        fun stopped() = cancel.get() || stop.get()
        var raf: RandomAccessFile? = null
        try {
            raf = RandomAccessFile(part, "rw")
            raf.setLength(end + 1)
            var pos = start
            var attempts = 0
            val buf = ByteArray(128 * 1024)
            while (pos <= end) {
                if (stopped()) return false
                var conn: HttpURLConnection? = null
                try {
                    conn = openConn(url, "bytes=$pos-$end")
                    val code = conn.responseCode
                    if (code != 206) return false
                    raf.seek(pos)
                    conn.inputStream.use { input ->
                        while (pos <= end) {
                            if (stopped()) {
                                try {
                                    input.close()
                                } catch (_: Exception) {
                                }
                                return false
                            }
                            val want = minOf(buf.size.toLong(), end - pos + 1).toInt()
                            val r = input.read(buf, 0, want)
                            if (r < 0) break
                            raf.write(buf, 0, r)
                            pos += r
                            report(r)
                        }
                    }
                    if (pos <= end) throw java.io.IOException("short read")
                    return true
                } catch (_: Exception) {
                    if (stopped()) return false
                    attempts++
                    if (attempts > MAX_ATTEMPTS) return false
                    try {
                        Thread.sleep(700L * attempts)
                    } catch (_: InterruptedException) {
                        return false
                    }
                } finally {
                    try {
                        conn?.disconnect()
                    } catch (_: Exception) {
                    }
                }
            }
            return true
        } catch (_: Exception) {
            return false
        } finally {
            try {
                raf?.close()
            } catch (_: Exception) {
            }
        }
    }

    /** One connection with resume. Used when the server does not support byte ranges. */
    private fun downloadSingle(
        url: String,
        part: File,
        total: Long,
        report: (Int) -> Unit,
        cancel: AtomicBoolean
    ): Boolean {
        var pos = 0L
        var attempts = 0
        val buf = ByteArray(128 * 1024)
        while (true) {
            if (cancel.get()) return false
            var conn: HttpURLConnection? = null
            try {
                conn = openConn(url, if (pos > 0) "bytes=$pos-" else null)
                val code = conn.responseCode
                val ranged = code == 206
                if (code != 200 && code != 206) return false
                if (pos > 0 && !ranged) {
                    pos = 0L
                    part.delete()
                }
                conn.inputStream.use { input ->
                    FileOutputStream(part, pos > 0).use { fos ->
                        while (true) {
                            if (cancel.get()) {
                                try {
                                    fos.flush()
                                } catch (_: Exception) {
                                }
                                return false
                            }
                            val r = input.read(buf)
                            if (r < 0) break
                            fos.write(buf, 0, r)
                            pos += r
                            report(r)
                        }
                    }
                }
                if (total > 0 && pos < total) throw java.io.IOException("short read")
                return part.length() > 0
            } catch (_: Exception) {
                if (cancel.get()) return false
                attempts++
                if (attempts > MAX_ATTEMPTS) return false
                try {
                    Thread.sleep(700L * attempts)
                } catch (_: InterruptedException) {
                    return false
                }
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun openConn(url: String, range: String?): HttpURLConnection {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "VRBoxPlayer")
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Connection", "keep-alive")
        }
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    companion object {
        const val REPO = "labibmahmud236-alt/VR-BOX"
        const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"

        private const val THREADS = 6
        private const val MIN_PARALLEL_BYTES = 4L * 1024 * 1024
        private const val MIN_CHUNK_BYTES = 1024L * 1024
        private const val MAX_ATTEMPTS = 6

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
