package com.vrbox.player.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

enum class Icon {
    BACK, FORWARD, CLOSE, CHECK, PLUS, UP, RELOAD, TABS, HOME, STAR, STAR_ON, BOOKMARK, HISTORY,
    EXTENSIONS, KEYBOARD, PLAY, PAUSE, PREV, NEXT, REWIND, FORWARD10, VOLUME_UP, VOLUME_DOWN,
    CC, CC_ON, SCREEN, TRASH, SEARCH, SORT, FOLDER, VIDEO, YOUTUBE, GLOBE, SCENES, SETTINGS,
    RECENTER, EXIT, MIC, TARGET, LIST, LINK
}

/** Vector icons drawn with Canvas primitives (no font glyphs, no image assets). */
object Icons {
    private val path = Path()
    private val oval = RectF()

    fun draw(c: Canvas, icon: Icon, cx: Float, cy: Float, size: Float, color: Int, p: Paint) {
        val s = size / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = (size * 0.095f).coerceAtLeast(2f)
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = color
        p.shader = null

        fun x(v: Float) = cx + v * s
        fun y(v: Float) = cy + v * s
        fun line(ax: Float, ay: Float, bx: Float, by: Float) = c.drawLine(x(ax), y(ay), x(bx), y(by), p)
        fun poly(fill: Boolean, vararg pts: Float) {
            path.reset()
            path.moveTo(x(pts[0]), y(pts[1]))
            var i = 2
            while (i + 1 < pts.size) {
                path.lineTo(x(pts[i]), y(pts[i + 1]))
                i += 2
            }
            path.close()
            p.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            c.drawPath(path, p)
            p.style = Paint.Style.STROKE
        }
        fun roundRectShape(fill: Boolean, l: Float, t: Float, r: Float, b: Float, rad: Float) {
            oval.set(x(l), y(t), x(r), y(b))
            p.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            c.drawRoundRect(oval, rad * s, rad * s, p)
            p.style = Paint.Style.STROKE
        }

        when (icon) {
            Icon.BACK -> { line(0.42f, -0.45f, -0.32f, 0f); line(-0.32f, 0f, 0.42f, 0.45f) }
            Icon.FORWARD -> { line(-0.42f, -0.45f, 0.32f, 0f); line(0.32f, 0f, -0.42f, 0.45f) }
            Icon.UP -> { line(-0.42f, -0.05f, 0f, -0.45f); line(0f, -0.45f, 0.42f, -0.05f); line(0f, -0.4f, 0f, 0.48f) }
            Icon.CLOSE -> { line(-0.42f, -0.42f, 0.42f, 0.42f); line(0.42f, -0.42f, -0.42f, 0.42f) }
            Icon.CHECK -> { line(-0.46f, 0.02f, -0.12f, 0.36f); line(-0.12f, 0.36f, 0.48f, -0.34f) }
            Icon.PLUS -> { line(-0.42f, 0f, 0.42f, 0f); line(0f, -0.42f, 0f, 0.42f) }
            Icon.RELOAD, Icon.RECENTER -> {
                oval.set(x(-0.42f), y(-0.42f), x(0.42f), y(0.42f))
                c.drawArc(oval, -70f, 300f, false, p)
                // arrow head at the start of the arc
                val ax = x(0.42f * cos(Math.toRadians(-70.0)).toFloat())
                val ay = y(0.42f * sin(Math.toRadians(-70.0)).toFloat())
                line(ax - 0.06f * s, ay + 0.34f * s, ax, ay)
                line(ax + 0.34f * s, ay + 0.2f * s, ax, ay)
                if (icon == Icon.RECENTER) {
                    p.style = Paint.Style.FILL
                    c.drawCircle(cx, cy, 0.13f * s, p)
                    p.style = Paint.Style.STROKE
                }
            }
            Icon.TABS -> {
                roundRectShape(false, -0.46f, -0.1f, 0.32f, 0.46f, 0.1f)
                roundRectShape(false, -0.3f, -0.46f, 0.46f, 0.12f, 0.1f)
            }
            Icon.HOME -> {
                poly(false, -0.5f, -0.02f, 0f, -0.5f, 0.5f, -0.02f)
                poly(false, -0.34f, -0.02f, -0.34f, 0.46f, 0.34f, 0.46f, 0.34f, -0.02f)
            }
            Icon.STAR, Icon.STAR_ON -> {
                path.reset()
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) 0.5f else 0.22f
                    val a = Math.toRadians((-90 + i * 36).toDouble())
                    val px = x((r * cos(a)).toFloat())
                    val py = y((r * sin(a)).toFloat())
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                if (icon == Icon.STAR_ON) {
                    p.style = Paint.Style.FILL
                    p.color = Theme.WARN
                    c.drawPath(path, p)
                    p.color = color
                } else {
                    c.drawPath(path, p)
                }
                p.style = Paint.Style.STROKE
            }
            Icon.BOOKMARK -> {
                poly(false, -0.3f, -0.46f, 0.3f, -0.46f, 0.3f, 0.5f, 0f, 0.24f, -0.3f, 0.5f)
            }
            Icon.HISTORY -> {
                oval.set(x(-0.44f), y(-0.44f), x(0.44f), y(0.44f))
                c.drawArc(oval, -50f, 300f, false, p)
                line(0f, -0.26f, 0f, 0.04f)
                line(0f, 0.04f, 0.24f, 0.2f)
            }
            Icon.EXTENSIONS -> {
                roundRectShape(false, -0.46f, -0.46f, 0.46f, 0.46f, 0.18f)
                line(-0.22f, 0f, 0.22f, 0f)
                line(0f, -0.22f, 0f, 0.22f)
            }
            Icon.KEYBOARD -> {
                roundRectShape(false, -0.5f, -0.3f, 0.5f, 0.3f, 0.1f)
                p.style = Paint.Style.FILL
                for (row in 0 until 2) for (col in 0 until 4) {
                    c.drawCircle(x(-0.3f + col * 0.2f), y(-0.1f + row * 0.19f), 0.045f * s, p)
                }
                c.drawRoundRect(RectF(x(-0.24f), y(0.12f), x(0.24f), y(0.2f)), 0.03f * s, 0.03f * s, p)
                p.style = Paint.Style.STROKE
            }
            Icon.PLAY -> poly(true, -0.3f, -0.46f, 0.46f, 0f, -0.3f, 0.46f)
            Icon.PAUSE -> {
                roundRectShape(true, -0.36f, -0.42f, -0.12f, 0.42f, 0.05f)
                roundRectShape(true, 0.12f, -0.42f, 0.36f, 0.42f, 0.05f)
            }
            Icon.PREV -> {
                roundRectShape(true, -0.46f, -0.4f, -0.32f, 0.4f, 0.04f)
                poly(true, 0.38f, -0.42f, -0.28f, 0f, 0.38f, 0.42f)
            }
            Icon.NEXT -> {
                roundRectShape(true, 0.32f, -0.4f, 0.46f, 0.4f, 0.04f)
                poly(true, -0.38f, -0.42f, 0.28f, 0f, -0.38f, 0.42f)
            }
            Icon.REWIND -> {
                poly(true, 0.04f, -0.36f, -0.44f, 0f, 0.04f, 0.36f)
                poly(true, 0.46f, -0.36f, -0.02f, 0f, 0.46f, 0.36f)
            }
            Icon.FORWARD10 -> {
                poly(true, -0.46f, -0.36f, 0.02f, 0f, -0.46f, 0.36f)
                poly(true, -0.04f, -0.36f, 0.44f, 0f, -0.04f, 0.36f)
            }
            Icon.VOLUME_UP, Icon.VOLUME_DOWN -> {
                poly(true, -0.48f, -0.16f, -0.28f, -0.16f, -0.04f, -0.4f, -0.04f, 0.4f, -0.28f, 0.16f, -0.48f, 0.16f)
                line(0.16f, -0.14f, 0.38f, -0.14f)
                if (icon == Icon.VOLUME_UP) line(0.27f, -0.25f, 0.27f, -0.03f)
            }
            Icon.CC, Icon.CC_ON -> {
                if (icon == Icon.CC_ON) {
                    roundRectShape(true, -0.5f, -0.34f, 0.5f, 0.34f, 0.12f)
                    p.style = Paint.Style.FILL
                    p.color = 0xFF0B1020.toInt()
                } else {
                    roundRectShape(false, -0.5f, -0.34f, 0.5f, 0.34f, 0.12f)
                    p.style = Paint.Style.FILL
                    p.color = color
                }
                p.textSize = size * 0.42f
                p.typeface = android.graphics.Typeface.DEFAULT_BOLD
                p.textAlign = Paint.Align.CENTER
                c.drawText("CC", cx, cy + size * 0.15f, p)
                p.color = color
                p.typeface = null
                p.style = Paint.Style.STROKE
            }
            Icon.SCREEN -> {
                roundRectShape(false, -0.5f, -0.34f, 0.5f, 0.2f, 0.08f)
                line(-0.2f, 0.4f, 0.2f, 0.4f)
                line(0f, 0.2f, 0f, 0.4f)
            }
            Icon.TRASH -> {
                line(-0.46f, -0.3f, 0.46f, -0.3f)
                poly(false, -0.16f, -0.3f, -0.12f, -0.44f, 0.12f, -0.44f, 0.16f, -0.3f)
                poly(false, -0.34f, -0.3f, -0.26f, 0.46f, 0.26f, 0.46f, 0.34f, -0.3f)
                line(-0.08f, -0.08f, -0.06f, 0.28f)
                line(0.08f, -0.08f, 0.06f, 0.28f)
            }
            Icon.SEARCH -> {
                oval.set(x(-0.44f), y(-0.44f), x(0.16f), y(0.16f))
                c.drawOval(oval, p)
                line(0.1f, 0.1f, 0.46f, 0.46f)
            }
            Icon.SORT -> {
                line(-0.46f, -0.32f, 0.2f, -0.32f)
                line(-0.46f, 0f, 0.06f, 0f)
                line(-0.46f, 0.32f, -0.08f, 0.32f)
                line(0.3f, -0.36f, 0.3f, 0.36f)
                line(0.14f, 0.2f, 0.3f, 0.36f)
                line(0.46f, 0.2f, 0.3f, 0.36f)
            }
            Icon.FOLDER -> {
                poly(true, -0.5f, -0.32f, -0.14f, -0.32f, -0.04f, -0.18f, 0.5f, -0.18f, 0.5f, 0.4f, -0.5f, 0.4f)
            }
            Icon.VIDEO -> {
                roundRectShape(false, -0.5f, -0.34f, 0.5f, 0.34f, 0.1f)
                poly(true, -0.16f, -0.2f, 0.24f, 0f, -0.16f, 0.2f)
            }
            Icon.YOUTUBE -> {
                p.style = Paint.Style.FILL
                p.color = 0xFFE5362E.toInt()
                oval.set(x(-0.5f), y(-0.34f), x(0.5f), y(0.34f))
                c.drawRoundRect(oval, 0.22f * s, 0.22f * s, p)
                p.color = 0xFFFFFFFF.toInt()
                path.reset()
                path.moveTo(x(-0.16f), y(-0.2f)); path.lineTo(x(0.24f), y(0f)); path.lineTo(x(-0.16f), y(0.2f)); path.close()
                c.drawPath(path, p)
                p.color = color
                p.style = Paint.Style.STROKE
            }
            Icon.GLOBE -> {
                oval.set(x(-0.46f), y(-0.46f), x(0.46f), y(0.46f))
                c.drawOval(oval, p)
                line(-0.46f, 0f, 0.46f, 0f)
                oval.set(x(-0.2f), y(-0.46f), x(0.2f), y(0.46f))
                c.drawOval(oval, p)
            }
            Icon.SCENES -> {
                p.style = Paint.Style.FILL
                p.textSize = size * 0.7f
                p.typeface = android.graphics.Typeface.DEFAULT_BOLD
                p.textAlign = Paint.Align.CENTER
                c.drawText("360", cx, cy + size * 0.22f, p)
                p.typeface = null
                p.style = Paint.Style.STROKE
            }
            Icon.SETTINGS -> {
                oval.set(x(-0.26f), y(-0.26f), x(0.26f), y(0.26f))
                c.drawOval(oval, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
                    line(ca * 0.36f, sa * 0.36f, ca * 0.5f, sa * 0.5f)
                }
            }
            Icon.EXIT -> {
                poly(false, -0.44f, -0.46f, -0.04f, -0.46f, -0.04f, 0.46f, -0.44f, 0.46f, -0.44f, -0.46f)
                line(-0.04f, 0f, 0.44f, 0f)
                line(0.24f, -0.2f, 0.44f, 0f)
                line(0.24f, 0.2f, 0.44f, 0f)
            }
            Icon.MIC -> {
                roundRectShape(false, -0.16f, -0.48f, 0.16f, 0.1f, 0.16f)
                oval.set(x(-0.34f), y(-0.24f), x(0.34f), y(0.26f))
                c.drawArc(oval, 0f, 180f, false, p)
                line(0f, 0.26f, 0f, 0.46f)
                line(-0.2f, 0.46f, 0.2f, 0.46f)
            }
            Icon.TARGET -> {
                oval.set(x(-0.3f), y(-0.3f), x(0.3f), y(0.3f))
                c.drawOval(oval, p)
                line(-0.48f, 0f, -0.3f, 0f); line(0.3f, 0f, 0.48f, 0f)
                line(0f, -0.48f, 0f, -0.3f); line(0f, 0.3f, 0f, 0.48f)
            }
            Icon.LIST -> {
                line(-0.46f, -0.3f, 0.46f, -0.3f)
                line(-0.46f, 0f, 0.46f, 0f)
                line(-0.46f, 0.3f, 0.46f, 0.3f)
            }
            Icon.LINK -> {
                oval.set(x(-0.48f), y(-0.2f), x(0.02f), y(0.2f))
                c.drawRoundRect(oval, 0.18f * s, 0.18f * s, p)
                oval.set(x(-0.02f), y(-0.2f), x(0.48f), y(0.2f))
                c.drawRoundRect(oval, 0.18f * s, 0.18f * s, p)
            }
        }
    }
}
