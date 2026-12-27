package app.sovervox.assistant.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A stopped utterance (even one awaiting init) cannot start or finish a later reply. */
internal class AndroidTtsVoice(private val ctx: Context) : SpeechTts {
    private class Utterance(val id: String) {
        val done = CountDownLatch(1)
        var queued = false
    }

    private val lock = Any()
    private val ready = CountDownLatch(1)
    @Volatile private var initOk = false
    private var engine: TextToSpeech? = null
    private var configured = false
    private var released = false
    private var sequence = 0L
    private var active: Utterance? = null

    override fun speak(text: String, stillWanted: () -> Boolean) {
        val (tts, request) = synchronized(lock) {
            if (released || !stillWanted()) return
            stopLocked()
            val tts = engine ?: TextToSpeech(ctx.applicationContext) { status ->
                initOk = status == TextToSpeech.SUCCESS
                ready.countDown()
            }.also { engine = it }
            val request = Utterance("sovervox_reply_${++sequence}")
            active = request
            tts to request
        }
        try {
            if (!ready.await(5, TimeUnit.SECONDS) || !initOk) return
            synchronized(lock) {
                if (active !== request || !stillWanted()) return
                if (!configured) {
                    runCatching { tts.language = Locale.getDefault() }
                    runCatching {
                        tts.setAudioAttributes(
                            android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                    }
                    if (tts.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) return
                    configured = true
                }
                // Serialize the final check and the enqueue with stop; no stale QUEUE_FLUSH can land later.
                request.queued = true
                if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, request.id) != TextToSpeech.SUCCESS) {
                    request.queued = false
                    return
                }
            }
            request.done.await((text.length * 70L + 4_000L).coerceAtMost(120_000L), TimeUnit.MILLISECONDS)
        } finally {
            // A timeout or interrupted wait must silence this request before returning to the mic.
            synchronized(lock) { if (active === request) stopLocked() }
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) = finished(utteranceId)
        @Deprecated("Superseded by onError(String, Int)")
        override fun onError(utteranceId: String?) = finished(utteranceId)
        override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)
        override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
    }

    private fun finished(id: String?) {
        synchronized(lock) {
            val request = active ?: return
            if (request.id != id) return
            active = null
            request.done.countDown()
        }
    }

    private fun stopLocked() {
        val request = active ?: return
        active = null
        if (request.queued) runCatching { engine?.stop() }
        request.done.countDown()
    }

    override fun stop() = synchronized(lock) { stopLocked() }

    override fun release() {
        val tts = synchronized(lock) {
            released = true
            stopLocked()
            ready.countDown()
            engine.also { engine = null }
        }
        runCatching { tts?.shutdown() }
    }
}
