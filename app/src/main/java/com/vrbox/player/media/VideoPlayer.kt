package com.vrbox.player.media

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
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
 *
 * Threading: ExoPlayer must only be used on the thread that built it (the main thread), while
 * the VR session calls this class from the GL thread. Every player call is therefore posted to
 * the main thread, and the getters return cached values that the main thread keeps up to date.
 */
class VideoPlayer(private val context: Context, private val prefs: AppPrefs) {

    private val main = Handler(Looper.getMainLooper())
    val player: ExoPlayer = ExoPlayer.Builder(context).build()
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null

    @Volatile var current: VideoItem? = null
        private set
    var playlist: List<VideoItem> = emptyList()
        private set

    /** Called when the playlist ends or a file fails. May be called on the main thread. */
    @Volatile var onEnded: (() -> Unit)? = null
    @Volatile var onError: ((String) -> Unit)? = null
    @Volatile var onChanged: (() -> Unit)? = null

    var subtitleEnabled = true
    private var cues: List<SubCue> = emptyList()
    private var lastSaveTime = 0L
    private var lastCacheTime = 0L

    // Cached player state (written on the main thread, read from the GL thread).
    @Volatile private var cachedPosition = 0L
    @Volatile private var cachedDuration = C.TIME_UNSET
    @Volatile private var cachedPlaying = false
    @Volatile private var cachedVolume = 1f
    @Volatile private var cachedEnded = false
    @Volatile private var cachedHasNext = false
    @Volatile private var cachedHasPrev = false
    @Volatile private var released = false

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
                refreshCache()
                if (playbackState == Player.STATE_ENDED) onEnded?.invoke()
                onChanged?.invoke()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshCache()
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
                refreshCache()
                onChanged?.invoke()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                refreshCache()
                onChanged?.invoke()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                refreshCache()
                onError?.invoke(error.errorCodeName + ": " + (error.message ?: "playback error"))
                onChanged?.invoke()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                refreshCache()
            }
        })
    }

    /** Runs [block] on the main thread unless the player has been released. */
    private fun post(block: () -> Unit) {
        if (released) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!released) block()
        } else {
            main.post { if (!released) block() }
        }
    }

    /** Main thread only. Copies the player state into the cached fields. */
    private fun refreshCache() {
        if (released) return
        try {
            cachedPosition = player.currentPosition.coerceAtLeast(0L)
            cachedDuration = player.duration
            cachedVolume = player.volume
            cachedPlaying = player.playWhenReady &&
                player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE
            cachedEnded = player.playbackState == Player.STATE_ENDED
            cachedHasNext = player.hasNextMediaItem()
            cachedHasPrev = player.hasPreviousMediaItem()
        } catch (_: Exception) {
        }
    }

    /** Called once from the GL thread with the texture created by the renderer. */
    fun attachTexture(st: SurfaceTexture) {
        surfaceTexture = st
        try {
            st.setDefaultBufferSize(1280, 720)
        } catch (_: Exception) {
        }
        val s = Surface(st)
        main.post {
            if (released) {
                try {
                    s.release()
                } catch (_: Exception) {
                }
                return@post
            }
            try {
                surface?.release()
            } catch (_: Exception) {
            }
            surface = s
            try {
                player.setVideoSurface(s)
            } catch (_: Exception) {
            }
        }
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
        val snapshot = items
        val idx = index.coerceIn(0, snapshot.size - 1)
        current?.let { saveResume(it) }
        playlist = snapshot
        val target = snapshot[idx]
        current = target
        loadSubtitle(target)
        val mediaItems = snapshot.map { MediaItem.Builder().setUri(it.uri).setMediaId(it.id.toString()).build() }
        val resume = prefs.getResume(target.id).coerceAtMost((target.durationMs - 4000L).coerceAtLeast(0L))
        cachedPosition = resume
        cachedDuration = target.durationMs
        post {
            player.setMediaItems(mediaItems, idx, resume)
            player.prepare()
            player.playWhenReady = true
            refreshCache()
            onChanged?.invoke()
        }
        onChanged?.invoke()
    }

    fun indexInPlaylist(): Int {
        val id = current?.id ?: return -1
        return playlist.indexOfFirst { it.id == id }
    }

    fun togglePlay() {
        post {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0)
                player.playWhenReady = true
            } else {
                player.playWhenReady = !player.playWhenReady
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
            }
            refreshCache()
            onChanged?.invoke()
        }
    }

    fun pause() {
        post {
            player.playWhenReady = false
            refreshCache()
            onChanged?.invoke()
        }
    }

    fun resume() {
        post {
            if (cachedEnded) player.seekTo(0)
            player.playWhenReady = true
            refreshCache()
            onChanged?.invoke()
        }
    }

    val isPlaying: Boolean
        get() = cachedPlaying

    val durationMs: Long
        get() {
            val d = cachedDuration
            return if (d != C.TIME_UNSET && d > 0) d else current?.durationMs ?: 0L
        }

    val positionMs: Long
        get() = cachedPosition

    fun seekTo(ms: Long) {
        val d = durationMs
        val target = if (d > 0) ms.coerceIn(0L, d) else ms.coerceAtLeast(0L)
        cachedPosition = target
        post {
            val dur = player.duration
            player.seekTo(if (dur != C.TIME_UNSET && dur > 0) target.coerceIn(0L, dur) else target.coerceAtLeast(0L))
            refreshCache()
            onChanged?.invoke()
        }
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    fun next() {
        post {
            if (player.hasNextMediaItem()) {
                saveResumeCurrent()
                player.seekToNextMediaItem()
                player.playWhenReady = true
            }
            refreshCache()
            onChanged?.invoke()
        }
    }

    fun previous() {
        post {
            if (player.hasPreviousMediaItem()) {
                saveResumeCurrent()
                player.seekToPreviousMediaItem()
                player.playWhenReady = true
            } else {
                player.seekTo(0)
            }
            refreshCache()
            onChanged?.invoke()
        }
    }

    fun volume(): Float = cachedVolume

    fun setVolume(v: Float) {
        val clamped = v.coerceIn(0f, 1f)
        cachedVolume = clamped
        post {
            player.volume = clamped
            refreshCache()
            onChanged?.invoke()
        }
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

    /** Call frequently from the render loop; refreshes the cached position and saves resume state. */
    fun tick() {
        val now = SystemClock.uptimeMillis()
        if (now - lastCacheTime < 300L) return
        lastCacheTime = now
        val save = now - lastSaveTime >= 1000L
        if (save) lastSaveTime = now
        post {
            refreshCache()
            if (save && current != null && player.playWhenReady && player.playbackState == Player.STATE_READY) {
                saveResumeCurrent()
            }
        }
    }

    fun release() {
        val finish = {
            try {
                saveResumeCurrent()
            } catch (_: Exception) {
            }
            released = true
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
        if (Looper.myLooper() == Looper.getMainLooper()) finish() else main.post(finish)
    }
}
