package com.apnasiri

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Speaks short messages aloud (on-device text to speech) and tells you when it has finished. */
class Speaker(ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private val waiting = ArrayList<Pair<String, () -> Unit>>()
    private val pending = HashMap<String, Runnable>()
    private var counter = 0

    init {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    tts?.apply {
                        language = Locale.getDefault()
                        setAudioAttributes(
                            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                        )
                        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(id: String?) {}
                            override fun onDone(id: String?) { complete(id) }
                            @Deprecated("Deprecated in Java")
                            override fun onError(id: String?) { complete(id) }
                        })
                    }
                    ready = true
                } else failed = true
                val queued = ArrayList(waiting); waiting.clear()
                queued.forEach { say(it.first, it.second) }
            }
        }
    }

    /** Speaks [text]; [onDone] runs on the main thread when finished (or immediately if speech isn't available). */
    fun say(text: String, onDone: () -> Unit = {}) {
        if (failed) { main.post(onDone); return }
        if (!ready) { waiting.add(text to onDone); return }
        val id = "u${counter++}"
        val finish = Runnable { if (pending.remove(id) != null) onDone() }
        pending[id] = finish
        main.postDelayed(finish, 3000L + text.length * 90L) // safety net if the engine never reports back
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun complete(id: String?) {
        val r = pending[id ?: return] ?: return
        main.removeCallbacks(r); main.post(r)
    }

    /** Stops talking right now and drops anything queued, without running the finish callbacks. */
    fun stop() {
        pending.values.forEach { main.removeCallbacks(it) }
        pending.clear(); waiting.clear(); tts?.stop()
    }

    fun shutdown() { tts?.stop(); tts?.shutdown(); tts = null }
}
