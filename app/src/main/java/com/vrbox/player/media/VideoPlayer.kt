package com.vrbox.player.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.vrbox.player.core.AppPrefs
import java.io.File

data class SubCue(val startMs: Long, val endMs: Long, val text: String)

/**
 * Media3 ExoPlayer wrapper. Video frames go to a SurfaceTexture texture that the VR renderer
 * draws on the floating screen (2D / side-by-side / 180° / 360°).
 *
 * Subtitles: a sibling .srt file with the same base name (next to the video or in Download/)
 * is parsed here and drawn by the renderer, so no extra player view is needed.
 */
class VideoPlayer(private val context: Context, private val prefs: AppPrefs) {

    val player: ExoPlayer = ExoPlayer.Builder(context).build()
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null

    var current: VideoItem? = null
        private set
    var playlist: List<VideoItem> = emptyList()
        private set

    /** Called when the playlist ends or a file fails. */
    var onEnded: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onChanged: (() -> Unit)? = null

    var subtitleEnabled = true
    private var cues: List<SubCue> = emptyList(  )
    private var lastSaveTime = 0L
    private var pendingSeekOnTransition = -1L

    init {
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) onEnded?.invoke()
                onChanged?.invoke()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onChanged?.invoke()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val item = resolveItem(mediaItem)
                if (item != null && item.id != current?.id) {
                    current?.let { saveResume(it) }
                    current = item
                    loadSubtitle(item)
                    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                        val pos = prefs.getResume(item.id)
                        if (pos > 0) player.seekTo(pos)
                    }
                }
                onChanged?.invoke()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                onError?.invoke(error.errorCodeName + ": " + (error.message ?: "playback error"))
                onChanged?.invoke()
            }
        })
    }

    /** Called once from the GL thread with the texture created by the renderer. */
    fun attachTexture(st: SurfaceTexture) {
        try {
            surface?.release()
        } catch (_: Exception) {
        }
        surfaceTexture = st
        st.setDefaultBufferSize(1280, 720)
        val s = Surface(st)
        surface = s
        player.setVideoSurface(s)
    }

    /** Call on the GL thread every frame while a video is active. */
    fun updateFrame() {
        try {
            surfaceTexture?.updateTexImage()
        } catch (_: Exception) {
        }
    }

    fun textureMatrix(out: FloatArray) {
        try {
            surfaceTexture?.getTransformMatrix(out)
        } catch (_: Exception) {
        }
    }

    private fun resolveItem(mediaItem: MediaItem?): VideoItem? {
        val id = mediaItem?.mediaId?.toLongOrNull() ?: return null
        return playlist.firstOrNull { it.id == id }
    }

    fun play(items: List<VideoItem>, index: Int) {
        if (items.isEmpty()) return
        val idx = index.coerceIn(0, items.size - 1)
        current?.let { saveResume(it) }
        playlist = items
        val mediaItems = items.map { MediaItem.Builder().setUri(it.uri).setMediaId(it.id.toString()).build() }
        val target = items[idx]
        current = target
        loadSubtitle(target)
        val resume = prefs.getResume(target.id).coerceAtMost((target.durationMs - 4000L).coerceAtLeast(0L))
        player.setMediaItems(mediaItems, idx, resume)
        player.prepare()
        player.playWhenReady = true
        onChanged?.invoke()
    }

    fun indexInPlaylist(): Int {
        val id = current?.id ?: return -1
        return playlist.indexOfFirst { it.id == id }
    }

    fun togglePlay() {
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.playWhenReady = true
        } else {
            player.playWhenReady = !player.playWhenReady
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
        onChanged?.invoke()
    }

    fun pause() {
        player.playWhenReady = false
    }

    fun resume() {
        player.playWhenReady = true
    }

    val isPlaying: Boolean
        get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE

    val durationMs: Long
        get() {
            val d = player.duration
            return if (d != C.TIME_UNSET && d > 0) d else current?.durationMs ?: 0L
        }

    val positionMs: Long
        get() = player.currentPosition.coerceAtLeast(0L)

    fun seekTo(ms: Long) {
        val d = durationMs
        player.seekTo(if (d > 0) ms.coerceIn(0L, d) else ms.coerceAtLeast(0L))
        onChanged?.invoke()
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    fun next() {
        if (player.hasNextMediaItem()) {
            saveResumeCurrent()
            player.seekToNextMediaItem()
            player.playWhenReady = true
        }
    }

    fun previous() {
        if (player.hasPreviousMediaItem()) {
            saveResumeCurrent()
            player.seekToPreviousMediaItem()
            player.playWhenReady = true
        } else {
            seekTo(0)
        }
    }

    fun volume(): Float = player.volume

    fun setVolume(v: Float) {
        player.volume = v.coerceIn(0f, 1f)
        onChanged?.invoke()
    }

    fun enableSubtitles(on: Boolean) {
        subtitleEnabled = on
        onChanged?.invoke()
    }

    fun hasSubtitles(): Boolean = cues.isNotEmpty()

    /** Cue text at the current position, or empty. */
    fun currentCueText(): String {
        if (!subtitleEnabled || cues.isEmpty()) return ""
        val pos = positionMs
        for (c in cues) {
            if (pos >= c.startMs && pos <= c.endMs) return c.text
        }
        return ""
    }

    private fun loadSubtitle(item: VideoItem) {
        cues = emptyList()
        try {
            val candidates = ArrayList<File>()
            val path = item.path
            if (path.isNotEmpty()) {
                val f = File(path)
                val base = f.name.substringBeforeLast('.', f.name)
                val dir = f.parentFile
                if (dir != null) {
                    candidates.add(File(dir, "$base.srt"))
                    candidates.add(File(dir, "$base.en.srt"))
                    candidates.add(File(dir, "$base.vtt"))
                }
            }
            val dl = android.os.Environment.getExternalStorageDirectory()
            val base2 = item.title
            candidates.add(File(dl, "Download/$base2.srt"))
            val sub = candidates.firstOrNull { it.exists() && it.canRead() }
            if (sub != null) {
                cues = if (sub.name.endsWith(".vtt", true)) parseVtt(sub) else parseSrt(sub)
            }
        } catch (_: Exception) {
            cues = emptyList()
        }
    }

    // ---- tiny SRT / VTT parsers ----
    private fun parseSrt(file: File): List<SubCue> {
        val out = ArrayList<SubCue>()
        val blocks = file.readText(charset("UTF-8")).replace("\r\n", "\n").replace('\r', '\n').split(Regex("\\n\\s*\\n"))
        val timeRe = Regex("(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})")
        for (b in blocks) {
            val lines = b.trim().split('\n')
            val ti = lines.indexOfFirst { it.contains("-->") }
            if (ti < 0) continue
            val m = timeRe.find(lines[ti]) ?: continue
            val g = m.groupValues
            fun ms(h: String, mi: String, s: String, f: String): Long {
                return ((h.toLong() * 60 + mi.toLong()) * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').take(3).toLong()
            }
            val start = ms(g[1], g[2], g[3], g[4])
            val end = ms(g[5], g[6], g[7], g[8])
            val textLines = lines.subList(ti + 1, lines.size).map { it.replace(Regex("<[^>]+>"), "").trim() }.filter { it.isNotEmpty() }
            if (textLines.isNotEmpty() && end > start) out.add(SubCue(start, end, textLines.joinToString("\n")))
        }
        out.sortBy { it.startMs }
        return out
    }

    private fun parseVtt(file: File): List<SubCue> = parseSrt(file)

    private fun saveResumeCurrent() {
        current?.let { saveResume(it) }
    }

    private fun saveResume(item: VideoItem) {
        try {
            prefs.setResume(item.id, player.currentPosition)
        } catch (_: Exception) {
        }
    }

    /** Call frequently from the render loop; saves the resume position about once a second. */
    fun tick() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSaveTime >= 1000L) {
            lastSaveTime = now
            if (current != null && player.playWhenReady && player.playbackState == Player.STATE_READY) {
                saveResumeCurrent()
            }
        }
    }

    fun release() {
        try {
            saveResumeCurrent()
        } catch (_: Exception) {
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
        try {
            surface?.release()
        } catch (_: Exception) {
        }
        surface = null
    }
}
