package com.vrbox.player.core

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Voice typing for the in-VR keyboard. Uses the phone's speech recognition service.
 * Results are delivered on the main thread.
 */
class VoiceInput(
    private val activity: Activity,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private var recognizer: SpeechRecognizer? = null
    var listening: Boolean = false
        private set

    fun start(languageTag: String) {
        if (listening) return
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                onError("Voice input is not available on this phone")
                return
            }
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(activity).also { rec ->
                rec.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        listening = false
                        onError("Voice input error $error")
                    }

                    override fun onResults(results: Bundle?) {
                        listening = false
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = list?.firstOrNull()
                        if (text.isNullOrBlank()) onError("No speech recognized") else onResult(text)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                recognizer = rec
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            listening = true
            r.startListening(intent)
        } catch (e: Exception) {
            listening = false
            onError("Voice input failed: ${e.message}")
        }
    }

    fun stop() {
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
        listening = false
    }

    fun release() {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
        listening = false
    }
}
