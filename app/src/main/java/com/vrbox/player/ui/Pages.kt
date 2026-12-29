package com.vrbox.player.ui

import android.graphics.Bitmap
import com.vrbox.player.core.AppPrefs
import com.vrbox.player.core.SceneInfo
import com.vrbox.player.media.FolderSummary
import com.vrbox.player.media.VideoItem
import com.vrbox.player.media.VideoSort
import java.util.Locale
import kotlin.math.roundToInt

/** Everything the pages need from the VR session. */
interface PageHost {
    val prefs: AppPrefs

    // navigation
    fun goHome()
    fun goFiles()
    fun goScenes()
    fun goSettings()
    fun goBrowser(url: String)
    fun goYouTube()
    fun goPlayer(item: VideoItem)
    fun openCalibration()
    fun exitVr()
    fun recenter()

    // files
    fun allVideos(): List<VideoItem>
    fun allFolders(): List<FolderSummary>
    fun refreshVideos()
    fun videoThumb(item: VideoItem): Bitmap?
    fun requestSearch(current: String)

    // scenes + backgrounds
    fun scenes(): List<SceneInfo>
    fun sceneThumb(scene: SceneInfo): Bitmap?
    fun selectScene(id: String)
    fun currentSceneId(): String
    fun hasCustomBackground(): Boolean
    fun customBgThumb(): Bitmap?
    /** Opens the phone's picture picker (leaves VR for a moment). */
    fun pickBackgroundPicture()

    // multi-screen
    fun openScreens()

    // settings
    fun settingsChanged(handChanged: Boolean = false)

    // state for the home screen
    fun isVrReady(): Boolean
    fun statusLine(): String
    fun fpsText(): String
}

object Fmt {
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun size(bytes: Long): String {
        if (bytes <= 0) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0) else String.format(Locale.US, "%.0f MB", mb)
    }
}

// =====================================================================================================
// HOME
// =====================================================================================================

class HomePage(private val host: PageHost) {
    @Volatile
    var dirty = true

    private class Tile(
        val id: String, val title: String, val sub: String, val icon: Icon,
        val colorA: Int, val colorB: Int, val iconColor: Int
    )

    private val tiles = listOf(
        Tile("home.videos", "Videos", "Local videos, folders & downloads", Icon.VIDEO, 0xFF2C6BFF.toInt(), 0xFF3D7BFF.toInt(), 0xFFFFFFFF.toInt()),
        Tile("home.youtube", "YouTube", "Search, browse and play", Icon.YOUTUBE, 0xFF3A1622.toInt(), 0xFF4A1D2C.toInt(), 0xFFFFFFFF.toInt()),
        Tile("home.browser", "Browser", "Full web with extensions", Icon.GLOBE, 0xFF1C5A5A.toInt(), 0xFF2A7A72.toInt(), 0xFFFFFFFF.toInt()),
        Tile("home.scenes", "Backgrounds", "12 scenes + your own pictures", Icon.SCENES, 0xFF3B2A7A.toInt(), 0xFF5238A8.toInt(), 0xFFFFFFFF.toInt()),
        Tile("home.settings", "Settings", "Optics, screen, hands, camera", Icon.SETTINGS, 0xFF243152.toInt(), 0xFF2E3D66.toInt(), 0xFFDCE6FF.toInt()),
        Tile("home.screens", "Multi-screen", "Open 1–3 screens, move and resize them", Icon.TABS, 0xFF1F2A44.toInt(), 0xFF28365A.toInt(), 0xFFDCE6FF.toInt()),
        Tile("home.calibrate", "Hand setup", "Range, speed, smoothing, camera view", Icon.TARGET, 0xFF1F2A44.toInt(), 0xFF28365A.toInt(), 0xFFDCE6FF.toInt()),
        Tile("home.exit", "Exit VR", "Back to the normal setup screen", Icon.EXIT, 0xFF4A1C22.toInt(), 0xFF63242C.toInt(), 0xFFFFD5D8.toInt())
    )

    fun draw(ui: UiCanvas) {
        ui.begin()
        ui.backgroundGradient()

        // Header
        ui.roundRect(40f, 34f, 74f, 74f, 20f, Theme.ACCENT)
        Icons.draw(ui.canvas, Icon.VIDEO, 77f, 71f, 44f, Theme.TEXT, ui.paintForIcons())
        ui.text("VR BOX PLAYER", 132f, 68f, 40f, Theme.TEXT, true)
        ui.text("Hands control everything. No screen touches needed.", 133f, 100f, 22f, Theme.TEXT_DIM)

        // Status chips (top right)
        val status = host.statusLine()
        val sw = ui.measure(status, 20f, true) + 34f
        ui.roundRect(1240f - sw, 44f, sw, 40f, 20f, 0x3335D07F)
        ui.circle(1240f - sw + 22f, 64f, 7f, Theme.GOOD)
        ui.text(status, 1240f - sw + 38f, 71f, 20f, Theme.TEXT, true, Align.LEFT, sw - 46f)

        // Tiles 4 x 2
        val margin = 40f
        val gap = 20f
        val tw = (1280f - 2 * margin - 3 * gap) / 4f
        val th = 208f
        for ((i, t) in tiles.withIndex()) {
            val col = i % 4
            val row = i / 4
            val x = margin + col * (tw + gap)
            val y = 150f + row * (th + gap)
            ui.roundRectGradient(x, y, tw, th, 26f, t.colorA, t.colorB)
            ui.roundRectStroke(x + 1.5f, y + 1.5f, tw - 3f, th - 3f, 26f, Theme.STROKE, 2f)
            ui.circle(x + 54f, y + 54f, 32f, 0x33FFFFFF)
            Icons.draw(ui.canvas, t.icon, x + 54f, y + 54f, 38f, t.iconColor, ui.paintForIcons())
            ui.text(t.title, x + 24f, y + 126f, 32f, Theme.TEXT, true, Align.LEFT, tw - 48f)
            ui.wrap(t.sub, x + 24f, y + 158f, tw - 48f, 20f, Theme.TEXT_DIM, false, 2, 26f)
            ui.hit(t.id, x, y, tw, th)
        }

        // Footer hint
        val fy = 628f
        ui.roundRect(margin, fy, 1280f - 2 * margin, 62f, 20f, 0x99131A2E.toInt())
        ui.text(
            "Pinch = click  •  Pinch + move = drag / scroll  •  Two fingers up + move = scroll  •  Palm 1 s = menu  •  Swipe ← → = back / forward  •  Mouse works too",
            margin + 24f, fy + 38f, 19f, Theme.TEXT_DIM, false, Align.LEFT, 1280f - 2 * margin - 48f
        )
        dirty = false
    }

    fun onClick(id: String) {
        when (id) {
            "home.videos" -> host.goFiles()
            "home.youtube" -> host.goYouTube()
            "home.browser" -> host.goBrowser("https://www.google.com/")
            "home.scenes" -> host.goScenes()
            "home.settings" -> host.goSettings()
            "home.screens" -> host.openScreens()
            "home.recenter" -> host.recenter()
            "home.calibrate" -> host.openCalibration()
            "home.exit" -> host.exitVr()
        }
    }
}

// =====================================================================================================
// FILES
// =====================================================================================================

class FilesPage(private val host: PageHost) {
    @Volatile
    var dirty = true

    var inFolder: String? = null
    var query: String = ""
    var sort: VideoSort = VideoSort.DATE
    var asc: Boolean = false
    private var scroll = 0f
    private var maxScroll = 0f

    private val folderRects = ArrayList<Pair<String, Float>>()   // "folder:<path>" -> y
    private val folderList = ArrayList<FolderSummary>()

    private val sortLabels = mapOf(
        VideoSort.NAME to "Name", VideoSort.DATE to "Date", VideoSort.DURATION to "Duration", VideoSort.SIZE to "Size"
    )

    fun reset() {
        inFolder = null
        query = ""
        scroll = 0f
        dirty = true
    }

    fun openSearch() {
        host.requestSearch(query)
    }

    fun applyQuery(q: String) {
        query = q
        scroll = 0f
        dirty = true
    }

    fun back(): Boolean {
        return if (inFolder != null) {
            inFolder = null
            scroll = 0f
            dirty = true
            true
        } else false
    }

    private fun filtered(): List<VideoItem> {
        val q = query.trim().lowercase()
        var list = host.allVideos().filter { it.folder == inFolder }
        if (q.isNotEmpty()) {
            list = list.filter { it.title.lowercase().contains(q) || it.fileName.lowercase().contains(q) || it.folder.lowercase().contains(q) }
        }
        val cmp = when (sort) {
            VideoSort.NAME -> compareBy<VideoItem> { it.title.lowercase() }
            VideoSort.DATE -> compareBy { it.dateModified }
            VideoSort.DURATION -> compareBy { it.durationMs }
            VideoSort.SIZE -> compareBy { it.sizeBytes }
        }
        list = if (asc) list.sortedWith(cmp) else list.sortedWith(cmp.reversed())
        return list
    }

    private fun folderFiltered(): List<FolderSummary> {
        val q = query.trim().lowercase()
        val all = host.allFolders()
        return if (q.isEmpty()) all else all.filter { it.folder.lowercase().contains(q) }
    }

    fun draw(ui: UiCanvas) {
        ui.begin()
        ui.backgroundGradient()

        // Header
        ui.iconButton("files.back", 36f, 24f, 76f, 76f, Icon.BACK)
        val folder = inFolder
        val title = if (folder == null) "Videos" else folder.substringAfterLast('/')
        val list = if (folder == null) emptyList() else filtered()
        val subtitle = if (folder == null) {
            val vids = host.allVideos()
            "${folderFiltered().size} folders  •  ${vids.size} videos  •  ${Fmt.size(vids.sumOf { it.sizeBytes })}"
        } else {
            val path = if (folder == "Internal storage") "Internal storage" else "/$folder"
            "$path  •  ${list.size} videos"
        }
        ui.text(title, 132f, 62f, 36f, Theme.TEXT, true, Align.LEFT, 560f)
        ui.text(subtitle, 133f, 92f, 20f, Theme.TEXT_DIM, false, Align.LEFT, 640f)

        // Search + sort
        val searchLabel = if (query.isEmpty()) "Search" else "“$query”"
        ui.iconButton("files.search", 800f, 24f, 250f, 76f, Icon.SEARCH, searchLabel, active = query.isNotEmpty())
        if (query.isNotEmpty()) ui.iconButton("files.clear_search", 1058f, 24f, 64f, 76f, Icon.CLOSE)
        val ascLabel = if (asc) "↑" else "↓"
        ui.iconButton("files.sort", 1136f, 24f, 108f, 76f, Icon.SORT, "${sortLabels[sort]} $ascLabel")
        ui.line(36f, 112f, 1244f, 112f, Theme.STROKE, 2f)

        folderRects.clear()
        if (folder == null) drawFolders(ui) else drawVideos(ui, list)

        dirty = false
    }

    private fun drawFolders(ui: UiCanvas) {
        val folders = folderFiltered()
        folderList.clear()
        folderList.addAll(folders)
        val top = 128f
        val bottom = 704f
        val viewH = bottom - top
        val cardW = 592f
        val cardH = 128f
        val gapX = 16f
        val gapY = 14f
        val rows = (folders.size + 1) / 2
        val contentH = rows * (cardH + gapY)
        maxScroll = (contentH - viewH).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)

        if (folders.isEmpty()) {
            ui.text("No video folders found", 640f, 360f, 34f, Theme.TEXT_DIM, true, Align.CENTER)
            ui.text("Add videos to your phone, then tap Refresh.", 640f, 404f, 24f, Theme.TEXT_FAINT, false, Align.CENTER)
            ui.button("files.refresh", 520f, 440f, 240f, 66f, "Refresh", Theme.BTN_PRIMARY, 24f, Icon.RELOAD)
            return
        }

        ui.canvas.save()
        ui.canvas.clipRect(28f, top, 1252f, bottom)
        for ((i, f) in folders.withIndex()) {
            val col = i % 2
            val row = i / 2
            val x = 36f + col * (cardW + gapX)
            val y = top + row * (cardH + gapY) - scroll
            if (y + cardH < top - 10f || y > bottom + 10f) continue
            ui.roundRect(x, y, cardW, cardH, 22f, Theme.PANEL)
            ui.roundRectStroke(x + 1f, y + 1f, cardW - 2f, cardH - 2f, 22f, Theme.STROKE, 1.5f)
            ui.circle(x + 52f, y + 64f, 34f, 0x333D7BFF)
            Icons.draw(ui.canvas, Icon.FOLDER, x + 52f, y + 64f, 36f, 0xFF8FB4FF.toInt(), ui.paintForIcons())
            val name = if (f.folder == "Internal storage") f.folder else f.folder.substringAfterLast('/')
            ui.text(name, x + 104f, y + 56f, 28f, Theme.TEXT, true, Align.LEFT, cardW - 130f)
            ui.text(
                "${f.count} videos  •  ${Fmt.duration(f.totalDurationMs)}",
                x + 104f, y + 90f, 21f, Theme.TEXT_DIM, false, Align.LEFT, cardW - 130f
            )
            if (f.folder != name) ui.text(f.folder, x + 104f, y + 113f, 17f, Theme.TEXT_FAINT, false, Align.LEFT, cardW - 130f)
            ui.hit("folder:${f.folder}", x, y, cardW, cardH)
        }
        ui.canvas.restore()
        drawScrollbar(ui, top, bottom, contentH, viewH)
    }

    private fun drawVideos(ui: UiCanvas, list: List<VideoItem>) {
        val top = 126f
        val bottom = 704f
        val viewH = bottom - top
        val cardW = 392f
        val cardH = 250f
        val gapX = 20f
        val gapY = 18f
        val rows = (list.size + 2) / 3
        val contentH = rows * (cardH + gapY)
        maxScroll = (contentH - viewH).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)

        if (list.isEmpty()) {
            ui.text(if (query.isNotEmpty()) "No videos match “$query”" else "This folder has no videos", 640f, 360f, 34f, Theme.TEXT_DIM, true, Align.CENTER)
            ui.text("Tap the arrows to go back.", 640f, 404f, 24f, Theme.TEXT_FAINT, false, Align.CENTER)
            return
        }

        // Header hint row inside content
        ui.canvas.save()
        ui.canvas.clipRect(24f, top, 1256f, bottom)
        for ((i, v) in list.withIndex()) {
            val col = i % 3
            val row = i / 3
            val x = 32f + col * (cardW + gapX)
            val y = top + 6f + row * (cardH + gapY) - scroll
            if (y + cardH < top - 10f || y > bottom + 10f) continue
            ui.roundRect(x, y, cardW, cardH, 22f, Theme.PANEL)
            val thumbH = 176f
            val bmp = host.videoThumb(v)
            if (bmp != null) {
                ui.imageRound(bmp, x + 6f, y + 6f, cardW - 12f, thumbH, 17f)
            } else {
                ui.roundRect(x + 6f, y + 6f, cardW - 12f, thumbH, 17f, 0xFF0E1526.toInt())
                Icons.draw(ui.canvas, Icon.VIDEO, x + cardW / 2f, y + 6f + thumbH / 2f, 56f, Theme.TEXT_FAINT, ui.paintForIcons())
            }
            // gradient strip for the duration badge
            val badge = Fmt.duration(v.durationMs)
            val bw = ui.measure(badge, 19f, true) + 22f
            ui.roundRect(x + cardW - bw - 14f, y + thumbH - 28f, bw, 30f, 10f, 0xCC0B1020.toInt())
            ui.text(badge, x + cardW - bw / 2f - 14f, y + thumbH - 7f, 19f, Theme.TEXT, true, Align.CENTER)
            ui.text(v.title, x + 16f, y + thumbH + 34f, 24f, Theme.TEXT, true, Align.LEFT, cardW - 32f)
            val meta = listOfNotNull(Fmt.size(v.sizeBytes).ifEmpty { null }, if (v.width > 0) "${v.width}×${v.height}" else null).joinToString("  •  ")
            ui.text(meta, x + 16f, y + thumbH + 60f, 18f, Theme.TEXT_DIM, false, Align.LEFT, cardW - 32f)
            ui.hit("video:${v.id}", x, y, cardW, cardH)
        }
        ui.canvas.restore()
        drawScrollbar(ui, top, bottom, contentH, viewH)
    }

    private fun drawScrollbar(ui: UiCanvas, top: Float, bottom: Float, contentH: Float, viewH: Float) {
        if (contentH <= viewH) return
        val trackH = bottom - top
        val thumbH = (viewH / contentH * trackH).coerceAtLeast(40f)
        val ty = top + (scroll / (contentH - viewH)) * (trackH - thumbH)
        ui.roundRect(1258f, top, 6f, trackH, 3f, 0x22FFFFFF)
        ui.roundRect(1258f, ty, 6f, thumbH, 3f, 0x88FFFFFF.toInt())
    }

    /** Drag scrolling in UI pixels (positive dy = finger moved down = content moves down). */
    fun drag(dy: Float) {
        scroll = (scroll - dy).coerceIn(0f, maxScroll)
        dirty = true
    }

    fun onClick(id: String) {
        when {
            id == "files.back" -> {
                if (!back()) host.goHome()
            }
            id == "files.search" -> openSearch()
            id == "files.clear_search" -> applyQuery("")
            id == "files.refresh" -> host.refreshVideos()
            id == "files.sort" -> {
                when {
                    sort == VideoSort.NAME && asc -> { asc = false }
                    sort == VideoSort.NAME && !asc -> { sort = VideoSort.DATE; asc = false }
                    sort == VideoSort.DATE && !asc -> { asc = true }
                    sort == VideoSort.DATE && asc -> { sort = VideoSort.DURATION; asc = false }
                    sort == VideoSort.DURATION && !asc -> { asc = true }
                    sort == VideoSort.DURATION && asc -> { sort = VideoSort.SIZE; asc = false }
                    else -> { sort = VideoSort.NAME; asc = true }
                }
                scroll = 0f
                dirty = true
            }
            id.startsWith("folder:") -> {
                inFolder = id.removePrefix("folder:")
                scroll = 0f
                dirty = true
            }
            id.startsWith("video:") -> {
                val vid = id.removePrefix("video:").toLongOrNull() ?: return
                val item = host.allVideos().firstOrNull { it.id == vid } ?: return
                host.goPlayer(item)
            }
        }
    }
}

// =====================================================================================================
// 360 SCENES
// =====================================================================================================

class ScenesPage(private val host: PageHost) {
    @Volatile
    var dirty = true
    private var dimValue = 0f
    private var dimRectX = 0f
    private var dimRectW = 1f

    fun draw(ui: UiCanvas) {
        ui.begin()
        ui.backgroundGradient()

        ui.iconButton("scenes.back", 36f, 24f, 76f, 76f, Icon.BACK)
        ui.text("Backgrounds", 132f, 62f, 36f, Theme.TEXT, true)
        ui.text("Tap a picture to change the place around you instantly", 133f, 92f, 20f, Theme.TEXT_DIM, false, Align.LEFT, 560f)

        // Scene dim slider in the header
        dimValue = host.prefs.sceneDim
        dimRectX = 904f
        dimRectW = 330f
        ui.text("Scene dim", dimRectX, 48f, 20f, Theme.TEXT, true)
        ui.text("${(dimValue * 100).roundToInt()}%", dimRectX + dimRectW, 48f, 20f, Theme.TEXT_DIM, false, Align.RIGHT)
        val cy = 78f
        ui.roundRect(dimRectX, cy - 5f, dimRectW, 10f, 5f, 0xFF2A3350.toInt())
        ui.roundRect(dimRectX, cy - 5f, (dimRectW * dimValue).coerceAtLeast(8f), 10f, 5f, Theme.ACCENT)
        ui.circle(dimRectX + dimRectW * dimValue, cy, 14f, Theme.TEXT)
        ui.hit("scenes.dim", dimRectX - 10f, 24f, dimRectW + 20f, 76f)

        ui.line(36f, 112f, 1244f, 112f, Theme.STROKE, 2f)

        val scenes = host.scenes()
        val current = host.currentSceneId()
        val hasCustom = host.hasCustomBackground()
        val margin = 26f
        val gapX = 12f
        val gapY = 10f
        val cols = 5
        val cardW = (1280f - 2 * margin - (cols - 1) * gapX) / cols
        val thumbH = cardW * 0.48f
        val cardH = thumbH + 40f
        val top = 122f

        // Card 0: the user's own picture from the phone
        run {
            val x = margin
            val y = top
            val selected = current == com.vrbox.player.core.CUSTOM_BACKGROUND_ID
            ui.roundRect(x, y, cardW, cardH, 18f, if (selected) 0xFF22386E.toInt() else Theme.PANEL)
            val bmp = if (hasCustom) host.customBgThumb() else null
            if (bmp != null) {
                ui.imageRound(bmp, x + 5f, y + 5f, cardW - 10f, thumbH, 13f)
            } else {
                ui.roundRect(x + 5f, y + 5f, cardW - 10f, thumbH, 13f, 0xFF0E1526.toInt())
                Icons.draw(ui.canvas, Icon.PLUS, x + cardW / 2f, y + 5f + thumbH / 2f, 42f, 0xFF8FB4FF.toInt(), ui.paintForIcons())
            }
            ui.text(if (hasCustom) "My picture" else "Add picture", x + 12f, y + thumbH + 27f, 20f, Theme.TEXT, true, Align.LEFT, cardW - 92f)
            if (selected) {
                ui.roundRectStroke(x + 2f, y + 2f, cardW - 4f, cardH - 4f, 18f, Theme.ACCENT, 4f)
                val cw = ui.measure("NOW", 15f, true) + 18f
                ui.roundRect(x + cardW - cw - 10f, y + 11f, cw, 24f, 12f, Theme.ACCENT)
                ui.text("NOW", x + cardW - cw / 2f - 10f, y + 28f, 15f, Theme.TEXT, true, Align.CENTER)
            }
            val bw = 76f
            ui.roundRect(x + cardW - bw - 8f, y + thumbH + 8f, bw, 26f, 13f, 0xEE1B2A4A.toInt())
            ui.roundRectStroke(x + cardW - bw - 7f, y + thumbH + 9f, bw - 2f, 24f, 13f, Theme.ACCENT, 1.5f)
            ui.text("Pick", x + cardW - bw / 2f - 8f, y + thumbH + 27f, 16f, Theme.TEXT, true, Align.CENTER)
            ui.hit("scene:${com.vrbox.player.core.CUSTOM_BACKGROUND_ID}", x, y, cardW, cardH)
            ui.hit("scenes.pick", x + cardW - bw - 12f, y + thumbH + 2f, bw + 8f, 38f)
        }

        for ((i, s) in scenes.withIndex()) {
            val idx = i + 1
            val col = idx % cols
            val row = idx / cols
            val x = margin + col * (cardW + gapX)
            val y = top + row * (cardH + gapY)
            val selected = s.id == current
            ui.roundRect(x, y, cardW, cardH, 18f, if (selected) 0xFF22386E.toInt() else Theme.PANEL)
            val bmp = host.sceneThumb(s)
            if (bmp != null) {
                ui.imageRound(bmp, x + 5f, y + 5f, cardW - 10f, thumbH, 13f)
            } else {
                ui.roundRect(x + 5f, y + 5f, cardW - 10f, thumbH, 13f, 0xFF0E1526.toInt())
            }
            ui.text(s.title, x + 12f, y + thumbH + 27f, 19f, Theme.TEXT, true, Align.LEFT, cardW - 24f)
            if (selected) {
                ui.roundRectStroke(x + 2f, y + 2f, cardW - 4f, cardH - 4f, 18f, Theme.ACCENT, 4f)
                val cw = ui.measure("NOW", 15f, true) + 18f
                ui.roundRect(x + cardW - cw - 10f, y + 11f, cw, 24f, 12f, Theme.ACCENT)
                ui.text("NOW", x + cardW - cw / 2f - 10f, y + 28f, 15f, Theme.TEXT, true, Align.CENTER)
            }
            ui.hit("scene:${s.id}", x, y, cardW, cardH)
        }

        val by = 640f
        ui.iconButton("scenes.calibrate", 1064f, by, 180f, 60f, Icon.TARGET, "Calibrate")
        ui.button("scenes.done", 860f, by, 190f, 60f, "Done", Theme.BTN_PRIMARY, 24f, Icon.CHECK)
        ui.button("scenes.pick", 660f, by, 190f, 60f, "Add picture", Theme.BTN_SECONDARY, 22f, Icon.PLUS)
        dirty = false
    }

    fun onClick(id: String) {
        when {
            id == "scenes.back" || id == "scenes.done" -> host.goHome()
            id == "scenes.calibrate" -> host.openCalibration()
            id == "scenes.pick" -> host.pickBackgroundPicture()
            id.startsWith("scene:") -> host.selectScene(id.removePrefix("scene:"))
        }
    }

    fun drag(id: String, x: Float) {
        if (id == "scenes.dim") {
            val v = ((x - dimRectX) / dimRectW).coerceIn(0f, 1f)
            host.prefs.sceneDim = v
            host.settingsChanged()
            dirty = true
        }
    }
}

// =====================================================================================================
// SETTINGS
// =====================================================================================================

class SettingsPage(private val host: PageHost) {
    @Volatile
    var dirty = true

    private class SliderDef(
        val id: String, val label: String, val min: Float, val max: Float,
        val get: () -> Float, val set: (Float) -> Unit, val format: (Float) -> String
    )

    private class ToggleDef(
        val id: String, val label: String, val sub: String,
        val get: () -> Boolean, val set: (Boolean) -> Unit
    )

    private val leftSliders: List<SliderDef> by lazy {
        val p = host.prefs
        listOf(
            SliderDef("set.lens", "Lens distortion", 0f, 1f, { p.lensDistortion }, { p.lensDistortion = it }, { "${(it * 100).roundToInt()}%" }),
            SliderDef("set.ipd", "Eye distance (IPD)", 52f, 76f, { p.ipdMm }, { p.ipdMm = it }, { "${it.roundToInt()} mm" }),
            SliderDef("set.size", "Screen size", 0.8f, 3.8f, { p.screenSizeM }, { p.screenSizeM = it }, { String.format(Locale.US, "%.1f m", it) }),
            SliderDef("set.dist", "Screen distance", 1.0f, 5.5f, { p.screenDistanceM }, { p.screenDistanceM = it }, { String.format(Locale.US, "%.1f m", it) }),
            SliderDef("set.curve", "Screen curve", 0f, 1f, { p.screenCurve }, { p.screenCurve = it }, { "${(it * 100).roundToInt()}%" }),
            SliderDef("set.bright", "Brightness", 0.3f, 1f, { p.brightness }, { p.brightness = it }, { "${(it * 100).roundToInt()}%" }),
            SliderDef("set.dim", "Scene dim", 0f, 1f, { p.sceneDim }, { p.sceneDim = it }, { "${(it * 100).roundToInt()}%" })
        )
    }

    private val rightSliders: List<SliderDef> by lazy {
        val p = host.prefs
        listOf(
            SliderDef("set.range", "Hand reach", 0.4f, 2.2f, { p.handRange }, { p.handRange = it }, { String.format(Locale.US, "%.1f×", it) }),
            SliderDef("set.speed", "Hand speed", 0.4f, 2.2f, { p.handSensitivity }, { p.handSensitivity = it }, { String.format(Locale.US, "%.1f×", it) }),
            SliderDef("set.smooth", "Cursor smoothing", 0f, 1f, { p.handSmoothing }, { p.handSmoothing = it }, { "${(it * 100).roundToInt()}%" })
        )
    }

    private val toggles: List<ToggleDef> by lazy {
        val p = host.prefs
        listOf(
            ToggleDef("set.lefthand", "Control with left hand", "Off = right hand", { p.leftHanded }, { p.leftHanded = it }),
            ToggleDef("set.gaze", "Gaze cursor (fallback)", "Look at a button for 2 seconds", { p.gazeFallback }, { p.gazeFallback = it }),
            ToggleDef("set.sound", "Sound feedback", "Short beeps on clicks", { p.soundFeedback }, { p.soundFeedback = it }),
            ToggleDef("set.fps", "Show performance", "FPS and hand tracker status", { p.showFps }, { p.showFps = it }),
            ToggleDef("set.flip", "Flip video vertically", "Use if videos play upside down", { p.videoFlip }, { p.videoFlip = it })
        )
    }

    private val rects = HashMap<String, FloatArray>()   // id -> [x, width]
    private var colLeftX = 40f
    private var colW = 0f
    private var topY = 0f
    private var rowH = 0f

    fun draw(ui: UiCanvas) {
        ui.begin()
        ui.backgroundGradient()

        ui.iconButton("set.back", 36f, 24f, 76f, 76f, Icon.BACK)
        ui.text("Settings", 132f, 62f, 36f, Theme.TEXT, true)
        ui.text("Changes apply live inside VR", 133f, 92f, 20f, Theme.TEXT_DIM)

        ui.iconButton("set.recenter", 884f, 24f, 172f, 76f, Icon.RECENTER, "Recenter")
        ui.iconButton("set.calibrate", 1068f, 24f, 176f, 76f, Icon.TARGET, "Calibrate")
        ui.line(36f, 112f, 1244f, 112f, Theme.STROKE, 2f)

        rects.clear()
        val gap = 24f
        colW = (1280f - 80f - gap) / 2f
        topY = 120f
        rowH = 72f

        // Left column: optics + screen + brightness, then camera fps selector
        var y = topY
        for (d in leftSliders) {
            val v = ((d.get() - d.min) / (d.max - d.min)).coerceIn(0f, 1f)
            ui.slider(d.id, colLeftX, y, colW, v, d.label, d.format(d.get()))
            rects[d.id] = floatArrayOf(colLeftX, colW, d.min, d.max)
            y += rowH
        }
        // Camera FPS segmented control (8th row)
        drawFpsRow(ui, colLeftX, y, colW)

        // Right column
        y = topY
        val rx = 40f + colW + gap
        for (d in rightSliders) {
            val v = ((d.get() - d.min) / (d.max - d.min)).coerceIn(0f, 1f)
            ui.slider(d.id, rx, y, colW, v, d.label, d.format(d.get()))
            rects[d.id] = floatArrayOf(rx, colW, d.min, d.max)
            y += rowH
        }
        for (t in toggles) {
            ui.roundRect(rx, y + 4f, colW, 60f, 16f, 0x66131A2E)
            ui.text(t.label, rx + 18f, y + 30f, 23f, Theme.TEXT, true, Align.LEFT, colW - 120f)
            ui.text(t.sub, rx + 18f, y + 52f, 17f, Theme.TEXT_FAINT, false, Align.LEFT, colW - 120f)
            ui.toggle(t.id, rx, y + 4f, colW, 60f, t.get())
            rects[t.id] = floatArrayOf(rx, colW, 0f, 0f)
            y += rowH
        }
        dirty = false
    }

    private fun drawFpsRow(ui: UiCanvas, x: Float, y: Float, ww: Float) {
        ui.text("Camera frame rate", x + 4f, y + 20f, 24f, Theme.TEXT, true)
        val opts = intArrayOf(15, 20, 25, 30)
        val bw = (ww - 12f - 3 * 8f) / 4f
        for ((i, fps) in opts.withIndex()) {
            val bx = x + i * (bw + 8f)
            val active = host.prefs.camFps == fps
            ui.roundRect(bx, y + 30f, bw, 38f, 12f, if (active) Theme.ACCENT else Theme.PANEL)
            ui.text("$fps fps", bx + bw / 2f, y + 56f, 21f, if (active) Theme.TEXT else Theme.TEXT_DIM, active, Align.CENTER)
            ui.hit("set.fps:$fps", bx, y + 26f, bw, 46f)
        }
    }

    fun onClick(id: String) {
        when {
            id == "set.back" -> host.goHome()
            id == "set.recenter" -> host.recenter()
            id == "set.calibrate" -> host.openCalibration()
            id.startsWith("set.fps:") -> {
                val fps = id.removePrefix("set.fps:").toIntOrNull() ?: return
                host.prefs.camFps = fps
                host.settingsChanged(true)
                dirty = true
            }
            id == "set.lefthand" -> {
                host.prefs.leftHanded = !host.prefs.leftHanded
                host.settingsChanged(true)
                dirty = true
            }
            id == "set.gaze" -> { host.prefs.gazeFallback = !host.prefs.gazeFallback; dirty = true }
            id == "set.sound" -> { host.prefs.soundFeedback = !host.prefs.soundFeedback; dirty = true }
            id == "set.fps" -> { host.prefs.showFps = !host.prefs.showFps; dirty = true }
            id == "set.flip" -> { host.prefs.videoFlip = !host.prefs.videoFlip; dirty = true }
        }
    }

    fun drag(id: String, x: Float) {
        val r = rects[id] ?: return
        val fx = ((x - r[0]) / r[1]).coerceIn(0f, 1f)
        val value = r[2] + fx * (r[3] - r[2])
        when (id) {
            "set.lens" -> host.prefs.lensDistortion = value
            "set.ipd" -> host.prefs.ipdMm = value
            "set.size" -> host.prefs.screenSizeM = value
            "set.dist" -> host.prefs.screenDistanceM = value
            "set.curve" -> host.prefs.screenCurve = value
            "set.bright" -> host.prefs.brightness = value
            "set.dim" -> host.prefs.sceneDim = value
            "set.range" -> host.prefs.handRange = value
            "set.speed" -> host.prefs.handSensitivity = value
            "set.smooth" -> host.prefs.handSmoothing = value
        }
        host.settingsChanged(id == "set.range" || id == "set.speed" || id == "set.smooth")
        dirty = true
    }
}
