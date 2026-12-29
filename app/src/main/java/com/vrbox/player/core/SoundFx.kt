package com.vrbox.player.core

import android.media.AudioManager
import android.media.ToneGenerator

/** Short non-verbal sounds for in-VR feedback. Never throws. */
class SoundFx {
    private var tone: ToneGenerator? = null

    init {
        tone = try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 55)
        } catch (_: Exception) {
            null
        }
    }

    fun click() = play(ToneGenerator.TONE_PROP_BEEP, 45)
    fun toggle() = play(ToneGenerator.TONE_PROP_ACK, 60)
    fun ok() = play(ToneGenerator.TONE_PROP_ACK, 90)
    fun warn() = play(ToneGenerator.TONE_SUP_ERROR, 140)

    private fun play(type: Int, ms: Int) {
        try {
            tone?.startTone(type, ms)
        } catch (_: Exception) {
        }
    }

    fun release() {
        try {
            tone?.release()
        } catch (_: Exception) {
        }
        tone = null
    }
}
