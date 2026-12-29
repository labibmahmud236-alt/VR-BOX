package com.vrbox.player.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/** Visual language shared by every in-VR page. All sizes are in 1280x720 UI pixels. */
object Theme {
    const val W = 1280
    const val H = 720

    const val BG_TOP = 0xFF0B1020.toInt()
    const val BG_BOTTOM = 0xFF16203A.toInt()
    const val PANEL = 0xFF1A2238.toInt()
    const val PANEL_HI = 0xFF243152.toInt()
    const val PANEL_SOFT = 0xFF131A2E.toInt()
    const val ACCENT = 0xFF3D7BFF.toInt()
    const val ACCENT_2 = 0xFF7B5CFF.toInt()
    const val PINK = 0xFFFF5C7A.toInt()
    const val GOOD = 0xFF35D07F.toInt()
    const val WARN = 0xFFFFC24B.toInt()
    const val DANGER = 0xFFE5484D.toInt()
    const val TEXT = 0xFFF2F6FF.toInt()
    const val TEXT_DIM = 0xFFA9B6D0.toInt()
    const val TEXT_FAINT = 0xFF6F7C99.toInt()
    const val STROKE = 0x40FFFFFF
    const val SCRIM = 0xB3070A14.toInt()

    // Button styles
    const val BTN_PRIMARY = 0
    const val BTN_SECONDARY = 1
    const val BTN_DANGER = 2
    const val BTN_GHOST = 3
    const val BTN_GOOD = 4
    const val BTN_ACTIVE = 5
}

data class Hit(val id: String, val rect: RectF)

enum class Align { LEFT, CENTER, RIGHT }

/**
 * Immediate-mode drawing surface for one GL texture. Pages draw and register hit regions in
 * the same pass; a tap is then dispatched by hit-testing the registered rectangles.
 */
class UiCanvas(val w: Int = Theme.W, val h: Int = Theme.H) {
    val bitmap: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas: Canvas = Canvas(bitmap)
    var hits: ArrayList<Hit> = ArrayList(72)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Dedicated paint for [Icons.draw] so icon state never leaks into shapes or text. */
    fun paintForIcons(): Paint {
        iconPaint.shader = null
        iconPaint.typeface = null
        iconPaint.textAlign = Paint.Align.LEFT
        iconPaint.alpha = 255
        return iconPaint
    }
    private val boldFace: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val normalFace: Typeface = Typeface.DEFAULT
    private val rect = RectF()

    val scaleX: Float get() = w / 1280f
    val scaleY: Float get() = h / 720f

    /** Starts a new frame. Pass a background colour, or null to clear to transparent (overlay). */
    fun begin(background: Int? = null) {
        hits = ArrayList(72)
        if (background != null) {
            canvas.drawColor(background)
        } else {
            canvas.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        }
    }

    fun backgroundGradient(top: Int = Theme.BG_TOP, bottom: Int = Theme.BG_BOTTOM) {
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
    }

    // ------------------------------------------------------------------ hit regions
    fun hit(id: String, x: Float, y: Float, ww: Float, hh: Float) {
        hits.add(Hit(id, RectF(x, y, x + ww, y + hh)))
    }

    fun hit(id: String, r: RectF) {
        hits.add(Hit(id, RectF(r)))
    }

    fun clearHits() {
        hits.clear()
    }

    fun hitTest(x: Float, y: Float): String? {
        for (i in hits.indices.reversed()) {
            val h = hits[i]
            if (h.rect.contains(x, y)) return h.id
        }
        return null
    }

    fun hitAt(x: Float, y: Float): Hit? {
        for (i in hits.indices.reversed()) {
            val h = hits[i]
            if (h.rect.contains(x, y)) return h
        }
        return null
    }

    // ------------------------------------------------------------------ shapes
    fun roundRect(x: Float, y: Float, ww: Float, hh: Float, r: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        rect.set(x, y, x + ww, y + hh)
        canvas.drawRoundRect(rect, r, r, paint)
    }

    fun roundRectGradient(x: Float, y: Float, ww: Float, hh: Float, r: Float, top: Int, bottom: Int) {
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(x, y, x + ww * 0.4f, y + hh, top, bottom, Shader.TileMode.CLAMP)
        rect.set(x, y, x + ww, y + hh)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null
    }

    fun roundRectStroke(x: Float, y: Float, ww: Float, hh: Float, r: Float, color: Int, stroke: Float = 2f) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = color
        rect.set(x, y, x + ww, y + hh)
        canvas.drawRoundRect(rect, r, r, paint)
    }

    fun circle(cx: Float, cy: Float, r: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(cx, cy, r, paint)
    }

    fun ring(cx: Float, cy: Float, r: Float, color: Int, stroke: Float = 3f) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = color
        canvas.drawCircle(cx, cy, r, paint)
    }

    fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, stroke: Float = 3f) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        canvas.drawLine(x1, y1, x2, y2, paint)
    }

    fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float, color: Int, stroke: Float = 10f) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        rect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(rect, start, sweep, false, paint)
    }

    // ------------------------------------------------------------------ text
    fun measure(s: String, size: Float, bold: Boolean = false): Float {
        textPaint.textSize = size
        textPaint.typeface = if (bold) boldFace else normalFace
        return textPaint.measureText(s)
    }

    fun ellipsize(s: String, maxWidth: Float, size: Float, bold: Boolean = false): String {
        if (measure(s, size, bold) <= maxWidth) return s
        var end = s.length
        while (end > 1) {
            end -= 1
            val cut = s.substring(0, end).trimEnd() + "…"
            if (measure(cut, size, bold) <= maxWidth) return cut
        }
        return "…"
    }

    fun text(
        s: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int = Theme.TEXT,
        bold: Boolean = false,
        align: Align = Align.LEFT,
        maxWidth: Float = 0f
    ): Float {
        val str = if (maxWidth > 0f) ellipsize(s, maxWidth, size, bold) else s
        textPaint.textSize = size
        textPaint.typeface = if (bold) boldFace else normalFace
        textPaint.color = color
        textPaint.textAlign = when (align) {
            Align.LEFT -> Paint.Align.LEFT
            Align.CENTER -> Paint.Align.CENTER
            Align.RIGHT -> Paint.Align.RIGHT
        }
        canvas.drawText(str, x, y, textPaint)
        return textPaint.measureText(str)
    }

    /** Draws wrapped text and returns the y position after the last line. */
    fun wrap(
        s: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        size: Float,
        color: Int = Theme.TEXT,
        bold: Boolean = false,
        maxLines: Int = 2,
        lineHeight: Float = size * 1.28f
    ): Float {
        val words = s.split(' ')
        val line = StringBuilder()
        var cy = y
        var lines = 0
        var i = 0
        while (i < words.size) {
            val word = words[i]
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (measure(candidate, size, bold) <= maxWidth) {
                line.setLength(0)
                line.append(candidate)
                i++
            } else if (line.isNotEmpty()) {
                lines++
                if (lines >= maxLines) {
                    text(ellipsize("$line …", maxWidth, size, bold), x, cy, size, color, bold)
                    return cy
                }
                text(line.toString(), x, cy, size, color, bold)
                cy += lineHeight
                line.setLength(0)
            } else {
                text(ellipsize(word, maxWidth, size, bold), x, cy, size, color, bold)
                i++
                if (lines + 1 >= maxLines) return cy
                lines++
                cy += lineHeight
            }
        }
        if (line.isNotEmpty()) {
            text(ellipsize(line.toString(), maxWidth, size, bold), x, cy, size, color, bold)
        }
        return cy
    }

    // ------------------------------------------------------------------ images
    private val dstRect = android.graphics.Rect()
    private val clipPath = android.graphics.Path()
    private val clipRect = RectF()

    fun image(bmp: Bitmap, x: Float, y: Float, ww: Float, hh: Float, alpha: Int = 255) {
        dstRect.set(x.toInt(), y.toInt(), (x + ww).toInt(), (y + hh).toInt())
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.alpha = alpha
        canvas.drawBitmap(bmp, null, dstRect, paint)
        paint.alpha = 255
    }

    fun imageRound(bmp: Bitmap, x: Float, y: Float, ww: Float, hh: Float, r: Float) {
        clipPath.reset()
        clipRect.set(x, y, x + ww, y + hh)
        clipPath.addRoundRect(clipRect, r, r, android.graphics.Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        image(bmp, x, y, ww, hh)
        canvas.restore()
    }

    // ------------------------------------------------------------------ widgets
    private fun styleColors(style: Int, active: Boolean): Pair<Int, Int> {
        return when (style) {
            Theme.BTN_PRIMARY -> Theme.ACCENT to Theme.TEXT
            Theme.BTN_DANGER -> Theme.DANGER to Theme.TEXT
            Theme.BTN_GOOD -> 0xFF1F7A4D.toInt() to Theme.TEXT
            Theme.BTN_GHOST -> 0x1AFFFFFF to Theme.TEXT
            Theme.BTN_ACTIVE -> 0xFF2C6BFF.toInt() to Theme.TEXT
            else -> Theme.PANEL to Theme.TEXT
        }
    }

    fun button(
        id: String,
        x: Float,
        y: Float,
        ww: Float,
        hh: Float,
        label: String,
        style: Int = Theme.BTN_SECONDARY,
        textSize: Float = 26f,
        icon: Icon? = null,
        iconColor: Int? = null,
        enabled: Boolean = true
    ) {
        val (bg, fg0) = styleColors(style, false)
        val fg = if (enabled) fg0 else Theme.TEXT_FAINT
        roundRect(x, y, ww, hh, 18f, if (enabled) bg else 0xFF141A2A.toInt())
        if (style == Theme.BTN_SECONDARY || style == Theme.BTN_GHOST) {
            roundRectStroke(x + 1f, y + 1f, ww - 2f, hh - 2f, 18f, Theme.STROKE, 2f)
        }
        if (icon != null) {
            val isz = minOf(hh * 0.56f, 46f)
            val tx = if (label.isEmpty()) x + ww / 2f else x + ww / 2f
            if (label.isEmpty()) {
                Icons.draw(canvas, icon, x + ww / 2f, y + hh / 2f, isz, iconColor ?: fg, paint)
            } else {
                Icons.draw(canvas, icon, x + ww / 2f, y + hh * 0.36f, isz, iconColor ?: fg, paint)
                text(label, x + ww / 2f, y + hh - hh * 0.16f, minOf(textSize * 0.72f, 22f), fg, false, Align.CENTER, ww - 12f)
            }
        } else {
            text(label, x + ww / 2f, y + hh / 2f + textSize * 0.36f, textSize, fg, true, Align.CENTER, ww - 16f)
        }
        if (enabled) hit(id, x, y, ww, hh)
    }

    fun iconButton(
        id: String,
        x: Float,
        y: Float,
        ww: Float,
        hh: Float,
        icon: Icon,
        label: String = "",
        active: Boolean = false,
        color: Int = Theme.TEXT,
        iconColor: Int? = null,
        enabled: Boolean = true
    ) {
        val bg = when {
            !enabled -> 0xFF12182A.toInt()
            active -> 0xFF2C6BFF.toInt()
            label.isEmpty() -> 0x1AFFFFFF
            else -> Theme.PANEL
        }
        roundRect(x, y, ww, hh, 16f, bg)
        if (!active && label.isNotEmpty()) roundRectStroke(x + 1f, y + 1f, ww - 2f, hh - 2f, 16f, Theme.STROKE, 1.5f)
        val fg = if (enabled) color else Theme.TEXT_FAINT
        if (label.isEmpty()) {
            Icons.draw(canvas, icon, x + ww / 2f, y + hh / 2f, minOf(ww, hh) * 0.52f, iconColor ?: fg, paint)
        } else {
            Icons.draw(canvas, icon, x + ww / 2f, y + hh * 0.40f, minOf(ww, hh) * 0.44f, iconColor ?: fg, paint)
            text(label, x + ww / 2f, y + hh - 10f, 17f, fg, false, Align.CENTER, ww - 6f)
        }
        if (enabled) hit(id, x, y, ww, hh)
    }

    /** Switch. Returns the hit id applied to the whole row (x..x+w). */
    fun toggle(id: String, x: Float, y: Float, ww: Float, hh: Float, on: Boolean) {
        val sw = 78f
        val sh = 42f
        val sx = x + ww - sw - 8f
        val sy = y + (hh - sh) / 2f
        roundRect(sx, sy, sw, sh, sh / 2f, if (on) Theme.ACCENT else 0xFF2A3350.toInt())
        circle(sx + if (on) sw - sh / 2f else sh / 2f, sy + sh / 2f, sh / 2f - 4f, Theme.TEXT)
        hit(id, x, y, ww, hh)
    }

    /** Slider from 0..1. The whole row is a draggable hit region with id "id". */
    fun slider(id: String, x: Float, y: Float, ww: Float, value: Float, label: String = "", valueText: String = "") {
        val v = value.coerceIn(0f, 1f)
        val trackX = x + 4f
        val trackW = ww - 8f
        val cy = y + 40f
        roundRect(trackX, cy - 5f, trackW, 10f, 5f, 0xFF2A3350.toInt())
        roundRect(trackX, cy - 5f, (trackW * v).coerceAtLeast(8f), 10f, 5f, Theme.ACCENT)
        circle(trackX + trackW * v, cy, 17f, Theme.TEXT)
        circle(trackX + trackW * v, cy, 8f, Theme.ACCENT)
        if (label.isNotEmpty()) text(label, x, y + 20f, 24f, Theme.TEXT, true)
        if (valueText.isNotEmpty()) text(valueText, x + ww, y + 20f, 22f, Theme.TEXT_DIM, false, Align.RIGHT)
        hit(id, x, y, ww, 62f)
    }

    fun chip(x: Float, y: Float, label: String, color: Int = Theme.ACCENT, textColor: Int = Theme.TEXT, size: Float = 20f): Float {
        val tw = measure(label, size, true) + 28f
        roundRect(x, y, tw, size + 16f, (size + 16f) / 2f, color)
        text(label, x + 14f, y + size + 3f, size, textColor, true)
        return tw
    }

    fun panel(x: Float, y: Float, ww: Float, hh: Float, r: Float = 28f, color: Int = Theme.PANEL) {
        roundRect(x, y, ww, hh, r, color)
        roundRectStroke(x + 1f, y + 1f, ww - 2f, hh - 2f, r, Theme.STROKE, 2f)
    }
}
