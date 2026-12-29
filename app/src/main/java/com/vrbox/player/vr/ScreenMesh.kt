package com.vrbox.player.vr

import kotlin.math.cos
import kotlin.math.sin

/**
 * Geometry of the floating screen. It is a flat or cylindrically curved quad centred at
 * (0, 0, -distance) in world space. The same grid is used for rendering and for exact ray
 * picking (click / drag coordinates), so the cursor lands exactly where the ray hits.
 */
class ScreenMesh {
    var width = 1.8f
        private set
    var height = 1.0125f
        private set
    var curve = 0.25f
        private set
    var distance = 2.6f
        private set

    val cols = 32
    private var built = false
    private var arc = 0f
    private var radius = 1f
    private var cosHalf = 1f

    /** Interleaved x, y, z, u, v for 2 * (cols + 1) vertices, triangle strip. */
    var vertices: FloatArray = FloatArray((cols + 1) * 2 * 5)
        private set

    fun rebuild(w: Float, h: Float, c: Float, d: Float): Boolean {
        // The first call must always build, even when the values equal the defaults,
        // otherwise [vertices] stays all zeros and the floating screen is invisible.
        if (built && w == width && h == height && c == curve && d == distance) return false
        width = w
        height = h
        curve = c
        distance = d
        arc = c * 1.15f
        if (arc < 0.001f) {
            arc = 0f
            radius = 1f
            cosHalf = 1f
        } else {
            radius = width / (2f * sin(arc / 2f))
            cosHalf = cos(arc / 2f)
        }
        build()
        built = true
        return true
    }

    private fun build() {
        var i = 0
        for (c in 0..cols) {
            val u = c / cols.toFloat()
            val top = local(u, 0f)
            vertices[i++] = top[0]; vertices[i++] = top[1]; vertices[i++] = top[2]; vertices[i++] = u; vertices[i++] = 0f
            val bottom = local(u, 1f)
            vertices[i++] = bottom[0]; vertices[i++] = bottom[1]; vertices[i++] = bottom[2]; vertices[i++] = u; vertices[i++] = 1f
        }
    }

    /** Local point on the surface for u (0..1 left→right) and v (0..1 top→bottom). */
    fun local(u: Float, v: Float): FloatArray {
        val x: Float
        val z: Float
        if (arc <= 0f) {
            x = (u - 0.5f) * width
            z = 0f
        } else {
            val a = (u - 0.5f) * arc
            x = radius * sin(a)
            z = radius * (cos(a) - cosHalf)
        }
        val y = (0.5f - v) * height
        return floatArrayOf(x, y, z)
    }

    /** World point on the surface. */
    fun worldPoint(u: Float, v: Float): FloatArray {
        val p = local(u, v)
        return floatArrayOf(p[0], p[1], -distance + p[2])
    }

    /**
     * Ray (world origin, unit direction) against the curved grid.
     * Returns the hit with texture coordinates u, v and distance along the ray.
     */
    fun raycast(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): ScreenHit? {
        // into screen-local space (centre of the screen at the origin)
        val lox = ox
        val loy = oy
        val loz = oz + distance

        // cheap bounding sphere reject around the screen centre
        val bound = (width * 0.62f + height * 0.6f)
        val tca = -(lox * dx + loy * dy + loz * dz)
        if (tca < -bound) return null
        val d2 = (lox * lox + loy * loy + loz * loz) - tca * tca
        if (d2 > bound * bound) {
            // also handle rays starting inside
            if ((lox * lox + loy * loy + loz * loz) > bound * bound) return null
        }

        var bestT = Float.MAX_VALUE
        var bestU = 0f
        var bestV = 0f
        var found = false

        for (c in 0 until cols) {
            val u0 = c / cols.toFloat()
            val u1 = (c + 1) / cols.toFloat()
            val a = local(u0, 0f)      // top-left
            val b = local(u0, 1f)      // bottom-left
            val cc = local(u1, 1f)     // bottom-right
            val d = local(u1, 0f)      // top-right
            // triangle 1: a, b, cc ; triangle 2: a, cc, d
            var t = intersect(lox, loy, loz, dx, dy, dz, a, b, cc)
            if (t > 0f && t < bestT) {
                bestT = t
                // weights for (a: u0,v0 | b: u0,v1 | cc: u1,v1)
                val b0 = bary(lox, loy, loz, dx, dy, dz, t, a, b, cc)
                bestU = u0 + (u1 - u0) * b0[2]
                bestV = b0[1] + b0[2]
                found = true
            }
            t = intersect(lox, loy, loz, dx, dy, dz, a, cc, d)
            if (t > 0f && t < bestT) {
                bestT = t
                val b0 = bary(lox, loy, loz, dx, dy, dz, t, a, cc, d)
                // a: (u0, v=0), cc: (u1, v=1), d: (u1, v=0)
                bestU = u0 + (u1 - u0) * (b0[1] + b0[2])
                bestV = b0[1]
                found = true
            }
        }
        if (!found) return null
        val px = ox + dx * bestT
        val py = oy + dy * bestT
        val pz = oz + dz * bestT
        return ScreenHit(bestU.coerceIn(0f, 1f), bestV.coerceIn(0f, 1f), bestT, floatArrayOf(px, py, pz))
    }

    private fun intersect(
        ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float,
        v0: FloatArray, v1: FloatArray, v2: FloatArray
    ): Float {
        val e1x = v1[0] - v0[0]; val e1y = v1[1] - v0[1]; val e1z = v1[2] - v0[2]
        val e2x = v2[0] - v0[0]; val e2y = v2[1] - v0[1]; val e2z = v2[2] - v0[2]
        val px = dy * e2z - dz * e2y
        val py = dz * e2x - dx * e2z
        val pz = dx * e2y - dy * e2x
        val det = e1x * px + e1y * py + e1z * pz
        if (det > -1e-7f && det < 1e-7f) return -1f
        val inv = 1f / det
        val tx = ox - v0[0]; val ty = oy - v0[1]; val tz = oz - v0[2]
        val u = (tx * px + ty * py + tz * pz) * inv
        if (u < 0f || u > 1f) return -1f
        val qx = ty * e1z - tz * e1y
        val qy = tz * e1x - tx * e1z
        val qz = tx * e1y - ty * e1x
        val v = (dx * qx + dy * qy + dz * qz) * inv
        if (v < 0f || u + v > 1f) return -1f
        val t = (e2x * qx + e2y * qy + e2z * qz) * inv
        return if (t > 0.01f) t else -1f
    }

    /** Barycentric weights (for v0, v1, v2) of the ray hit at distance t. */
    private fun bary(
        ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float, t: Float,
        v0: FloatArray, v1: FloatArray, v2: FloatArray
    ): FloatArray {
        val px = ox + dx * t; val py = oy + dy * t; val pz = oz + dz * t
        val v0x = v1[0] - v0[0]; val v0y = v1[1] - v0[1]; val v0z = v1[2] - v0[2]
        val v1x = v2[0] - v0[0]; val v1y = v2[1] - v0[1]; val v1z = v2[2] - v0[2]
        val v2x = px - v0[0]; val v2y = py - v0[1]; val v2z = pz - v0[2]
        val d00 = v0x * v0x + v0y * v0y + v0z * v0z
        val d01 = v0x * v1x + v0y * v1y + v0z * v1z
        val d11 = v1x * v1x + v1y * v1y + v1z * v1z
        val d20 = v2x * v0x + v2y * v0y + v2z * v0z
        val d21 = v2x * v1x + v2y * v1y + v2z * v1z
        val denom = d00 * d11 - d01 * d01
        if (denom > -1e-9f && denom < 1e-9f) return floatArrayOf(1f, 0f, 0f)
        val v = (d11 * d20 - d01 * d21) / denom
        val w = (d00 * d21 - d01 * d20) / denom
        return floatArrayOf(1f - v - w, v, w)
    }
}
