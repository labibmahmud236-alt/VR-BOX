package com.vrbox.player.vr

import android.opengl.GLES30
import android.util.Log

data class ScreenHit(val u: Float, val v: Float, val distance: Float, val point: FloatArray)

/** Everything the session needs from the GL renderer. Keeps the GL code replaceable. */
interface GlPort {
    fun raycast(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): ScreenHit?
    fun uploadContentBitmap(bmp: android.graphics.Bitmap)
    fun uploadOverlayBitmap(bmp: android.graphics.Bitmap)
    fun setScene(id: String, file: String)
    fun setContentKind(kind: Int, sbs: Boolean, flip: Boolean)
    fun setOverlayVisible(visible: Boolean)
    fun setCursor(visible: Boolean, u: Float, v: Float, dwell: Float)
    fun setVideoMatrix(m: FloatArray)
}

/** GLES 3.0 helpers: shader compilation, buffers and textures. */
object GlUtil {
    private const val TAG = "VRBoxGl"

    fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw RuntimeException("Shader compile failed: $log")
        }
        return shader
    }

    fun link(vs: String, fs: String): Int {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, v)
        GLES30.glAttachShader(prog, f)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            throw RuntimeException("Program link failed: $log")
        }
        return prog
    }

    fun newBuffer(): Int {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        return ids[0]
    }

    fun uploadFloatBuffer(bufferId: Int, data: FloatArray) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufferId)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4,
            java.nio.ByteBuffer.allocateDirect(data.size * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().put(data).position(0),
            GLES30.GL_STATIC_DRAW
        )
    }

    fun uploadShortIndices(bufferId: Int, data: ShortArray) {
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufferId)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER, data.size * 2,
            java.nio.ByteBuffer.allocateDirect(data.size * 2).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(data).position(0),
            GLES30.GL_STATIC_DRAW
        )
    }

    fun genTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        return ids[0]
    }

    fun check(where: String) {
        val err = GLES30.glGetError()
        if (err != GLES30.GL_NO_ERROR) Log.w(TAG, "GL error 0x${Integer.toHexString(err)} at $where")
    }
}
