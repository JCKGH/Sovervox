package app.sovervox.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import app.sovervox.assistant.config.SovervoxConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

/**
 * Network TTS download + single MediaPlayer. Every playback owns its own cache file and its own player, so
 * two replies can hand over without one deleting the audio the other is still reading.
 */
internal class CloudTtsPlayback(private val ctx: Context, private val http: OkHttpClient) : CloudVoice {
    private class Handle(val player: MediaPlayer, val file: File) {
        var closed = false
    }

    private val lock = Any()
    private var current: Handle? = null

    override fun synthesize(cfg: SovervoxConfig, apiKey: String?, text: String): ByteArray {
        val base = cfg.ttsBaseUrl.trim().trimEnd('/')
        val url = if (base.endsWith("/audio/speech")) base else "$base/audio/speech"
        val payload = JSONObject().apply {
            put("model", cfg.ttsModel.trim())
            put("voice", cfg.ttsVoice.trim())
            put("input", text)
            put("response_format", "mp3")
        }
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .apply { if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer ${apiKey.trim()}") }
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("TTS HTTP ${resp.code}")
            return resp.body?.bytes()?.takeIf { it.isNotEmpty() } ?: error("Empty TTS audio")
        }
    }

    override fun play(file: File, stillWanted: () -> Boolean, onDone: (Throwable?) -> Unit): Boolean {
        if (!stillWanted()) {
            file.delete()
            return false
        }
        val player = MediaPlayer()
        val handle = Handle(player, file)
        try {
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            AudioRoute.applyPreferredOutput(ctx, player)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { finish(handle, onDone, null) }
            player.setOnErrorListener { _, _, _ ->
                finish(handle, onDone, IllegalStateException("Playback error"))
                true
            }
            player.prepare() // May block. No stop or replacement waits for preparation.
            synchronized(lock) {
                if (handle.closed || !stillWanted()) {
                    closeLocked(handle)
                    return false
                }
                current?.let(::closeLocked)
                current = handle
                player.start()
                return true
            }
        } catch (e: Exception) {
            finish(handle, onDone, e)
            return false
        }
    }

    private fun finish(handle: Handle, onDone: (Throwable?) -> Unit, error: Throwable?) {
        if (synchronized(lock) { closeLocked(handle) }) onDone(error)
    }

    private fun closeLocked(handle: Handle): Boolean {
        if (handle.closed) return false
        handle.closed = true
        if (current === handle) current = null
        runCatching { handle.player.stop() }
        runCatching { handle.player.release() }
        handle.file.delete()
        return true
    }

    override fun stop() {
        synchronized(lock) { current?.let(::closeLocked) }
    }

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
