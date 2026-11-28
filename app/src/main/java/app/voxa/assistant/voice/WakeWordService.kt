package app.voxa.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import androidx.core.content.ContextCompat
import app.voxa.assistant.VoxaApp
import app.voxa.assistant.config.ConfigStore
import app.voxa.assistant.ui.MainActivity
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.k2fsa.sherpa.onnx.getFeatureConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Always-on local wake-word foreground service using sherpa-onnx KWS (zipformer 3.3M) gated by Silero VAD.
 *
 * Design highlights:
 * - Zero audio leaves the phone while listening for the wake phrase.
 * - Silero VAD gates the KWS model so CPU/battery stay low in quiet rooms, with a 1-second ring pre-roll
 *   so short leading words like "Hey" are never clipped.
 * - Pauses microphone capture immediately when Voxa's active voice turn starts (no dead-air recorder fight)
 *   and resumes automatically once the turn completes.
 */
class WakeWordService : Service() {
    companion object {
        private const val CHANNEL_ID = "voxa_wake_word"
        private const val NOTIF_ID = 1001
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 512 // 32 ms (matches Silero VAD window)
        private const val PRE_ROLL_SAMPLES = SAMPLE_RATE // 1 second pre-roll
        private const val HANGOVER_SAMPLES = SAMPLE_RATE // 1 second hangover after speech

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        @Volatile
        private var pausedForTurn = false

        fun pauseForActiveTurn() {
            pausedForTurn = true
        }

        fun resumeAfterTurn() {
            pausedForTurn = false
        }

        fun start(ctx: Context) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return
            }
            val intent = Intent(ctx, WakeWordService::class.java)
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, WakeWordService::class.java))
        }
    }

    @Volatile
    private var stopFlag = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        val cfg = ConfigStore.load(applicationContext)
        startForeground(
            NOTIF_ID,
            buildNotification(cfg.wakePhrase),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        if (worker == null || worker?.isAlive != true) {
            stopFlag = false
            worker = Thread(::listenLoop, "voxa-wake-word").apply {
                isDaemon = true
                start()
            }
        }
        _running.value = true
        return START_STICKY
    }

    override fun onDestroy() {
        stopFlag = true
        worker?.interrupt()
        worker = null
        _running.value = false
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun listenLoop() {
        val cfg = ConfigStore.load(applicationContext)
        val keywordLines = runCatching {
            WakePhraseEncoder.buildKeywordLines(
                assets = assets,
                rawPhrases = cfg.wakePhrase.ifBlank { "hey voxa" },
                boost = 1.5f,
                threshold = cfg.wakeSensitivity,
            )
        }.getOrDefault("")

        if (keywordLines.isBlank()) {
            stopSelf()
            return
        }

        var vad: Vad? = null
        var kws: KeywordSpotter? = null
        var stream: OnlineStream? = null

        try {
            vad = Vad(
                assets,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "vad/silero_vad.onnx",
                        threshold = 0.5f,
                        minSilenceDuration = 0.25f,
                        minSpeechDuration = 0.20f,
                        windowSize = CHUNK_SAMPLES,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                ),
            )
            kws = KeywordSpotter(
                assets,
                KeywordSpotterConfig(
                    featConfig = getFeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                            decoder = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                            joiner = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.onnx",
                        ),
                        tokens = "kws/tokens.txt",
                        modelType = "zipformer2",
                        numThreads = 1,
                    ),
                    keywordsFile = "kws/keywords.txt",
                    keywordsScore = 1.5f,
                    keywordsThreshold = cfg.wakeSensitivity,
                    numTrailingBlanks = 2,
                ),
            )

            val preRoll = FloatRingBuffer(PRE_ROLL_SAMPLES)
            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)
            var seen = 0L
            var lastSpeech = Long.MIN_VALUE / 2
            var lastTriggerMs = 0L

            while (!stopFlag) {
                if (pausedForTurn) {
                    stream?.release()
                    stream = null
                    vad.reset()
                    preRoll.clear()
                    Thread.sleep(80)
                    continue
                }

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(CHUNK_SAMPLES * 4)

                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    Thread.sleep(500)
                    continue
                }

                try {
                    recorder.startRecording()
                    while (!stopFlag && !pausedForTurn) {
                        val n = recorder.read(shortBuf, 0, shortBuf.size)
                        if (n <= 0) continue
                        for (i in 0 until n) floatBuf[i] = shortBuf[i] / 32768f
                        val chunk = if (n == floatBuf.size) floatBuf else floatBuf.copyOf(n)

                        seen += n
                        vad.acceptWaveform(chunk)
                        val speech = vad.isSpeechDetected()
                        while (!vad.empty()) vad.pop()
                        preRoll.push(chunk)
                        if (speech) lastSpeech = seen

                        if (speech && stream == null) {
                            stream = kws.createStream(keywordLines)
                            stream.acceptWaveform(preRoll.drain(), SAMPLE_RATE)
                        } else if (stream != null) {
                            stream.acceptWaveform(chunk, SAMPLE_RATE)
                        }

                        val activeStream = stream
                        if (activeStream != null) {
                            var triggered = false
                            while (kws.isReady(activeStream)) {
                                kws.decode(activeStream)
                                val kw = kws.getResult(activeStream).keyword
                                if (kw.isNotBlank()) {
                                    kws.reset(activeStream)
                                    triggered = true
                                }
                            }
                            if (triggered) {
                                preRoll.clear()
                                val now = System.currentTimeMillis()
                                if (now - lastTriggerMs > 2_000L) {
                                    lastTriggerMs = now
                                    pausedForTurn = true
                                    activeStream.release()
                                    stream = null
                                    vad.reset()
                                    onWakeDetected()
                                    break
                                }
                            } else if (!speech && seen - lastSpeech > HANGOVER_SAMPLES) {
                                activeStream.release()
                                stream = null
                            }
                        }
                    }
                } finally {
                    runCatching { recorder.stop() }
                    recorder.release()
                }
            }
        } catch (_: InterruptedException) {
            // Normal shutdown
        } catch (_: Throwable) {
            // Keep process alive; user can toggle wake word in Settings
        } finally {
            stream?.release()
            vad?.release()
            kws?.release()
        }
    }

    private fun onWakeDetected() {
        val svc = VoxaVoiceInteractionService.instance
        if (svc != null && svc.showOverlay(fromKeyguard = false)) {
            return
        }
        val launch = Intent(applicationContext, MainActivity::class.java).apply {
            action = Intent.ACTION_VOICE_COMMAND
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(launch) }
            .onFailure { VoxaApp.instance.controller.startVoiceTurn() }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wake Word Listener",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "Keeps on-device local wake-word detection active"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(phrase: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Voxa listening locally")
            .setContentText("Say \"${phrase.ifBlank { "Hey Voxa" }}\" — audio stays on device")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}

class WakeWordBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            val cfg = ConfigStore.load(context.applicationContext)
            if (cfg.wakeWordEnabled) {
                WakeWordService.start(context.applicationContext)
            }
        }
    }
}

internal class FloatRingBuffer(capacity: Int) {
    private val buf = FloatArray(capacity)
    private var start = 0
    private var size = 0

    fun push(samples: FloatArray) {
        for (v in samples) {
            buf[(start + size) % buf.size] = v
            if (size < buf.size) size++ else start = (start + 1) % buf.size
        }
    }

    fun drain(): FloatArray {
        val out = FloatArray(size)
        for (i in 0 until size) {
            out[i] = buf[(start + i) % buf.size]
        }
        clear()
        return out
    }

    fun clear() {
        start = 0
        size = 0
    }
}
