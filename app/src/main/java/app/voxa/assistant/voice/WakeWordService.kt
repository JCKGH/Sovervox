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
        private const val HANGOVER_SAMPLES = SAMPLE_RATE * 3 / 2 // 1.5 second hangover after speech

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _statusDetail = MutableStateFlow("Off")
        val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()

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
                _lastError.value = "Microphone permission not granted."
                _statusDetail.value = "Needs microphone permission"
                return
            }
            _lastError.value = null
            _statusDetail.value = "Starting…"
            val intent = Intent(ctx, WakeWordService::class.java)
            runCatching { ContextCompat.startForegroundService(ctx, intent) }.onFailure { err ->
                _lastError.value = "Could not start wake service: ${err.message}"
                _statusDetail.value = "Start failed"
            }
        }

        fun stop(ctx: Context) {
            _statusDetail.value = "Off"
            ctx.stopService(Intent(ctx, WakeWordService::class.java))
        }
    }

    @Volatile
    private var stopFlag = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _lastError.value = "Microphone permission not granted."
            _statusDetail.value = "Needs microphone permission"
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        val cfg = ConfigStore.load(applicationContext)
        try {
            startForeground(
                NOTIF_ID,
                buildNotification(cfg.wakePhrase),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (t: Throwable) {
            _lastError.value = "Foreground service failed: ${t.message}"
            _statusDetail.value = "Start failed"
            stopSelf()
            return START_NOT_STICKY
        }
        // Always restart worker so updated wake phrase / sensitivity take effect immediately
        stopFlag = true
        worker?.interrupt()
        worker?.join(400)
        stopFlag = false
        worker = Thread(::listenLoop, "voxa-wake-word").apply {
            isDaemon = true
            start()
        }
        _running.value = true
        return START_STICKY
    }

    override fun onDestroy() {
        stopFlag = true
        worker?.interrupt()
        worker = null
        _running.value = false
        _statusDetail.value = "Off"
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun listenLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val cfg = ConfigStore.load(applicationContext)
        val phrase = cfg.wakePhrase.ifBlank { "Hey Voxa" }
        // Build keyword lines including common phonetic/ASR variants so rare names like
        // "Hey Voxa" or "Hey Graphene" trigger reliably across accents and speakers.
        val variants = WakePhraseEncoder.expandVariants(phrase)
        val keywordLines = runCatching {
            WakePhraseEncoder.buildKeywordLines(
                assets = assets,
                rawPhrases = variants.joinToString("\n"),
                boost = 2.0f,
                threshold = cfg.wakeSensitivity.coerceAtMost(0.25f),
            )
        }.onFailure { err ->
            _lastError.value = "Wake phrase encoding error: ${err.message}"
            _statusDetail.value = "Encoding error"
        }.getOrDefault("")

        if (keywordLines.isBlank()) {
            _lastError.value = "Could not encode wake phrase '$phrase'. Try plain English words like 'Hey Voxa'."
            _statusDetail.value = "Invalid wake phrase"
            stopSelf()
            return
        }
        android.util.Log.i("VoxaWake", "Wake loop starting: phrase='$phrase' variants=${variants.size} lines=${keywordLines.replace("\n", " | ")}")

        var vad: Vad? = null
        var kws: KeywordSpotter? = null
        var stream: OnlineStream? = null

        try {
            _statusDetail.value = "Loading wake model…"
            vad = Vad(
                assets,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "vad/silero_vad.onnx",
                        threshold = 0.35f,
                        minSilenceDuration = 0.25f,
                        minSpeechDuration = 0.12f,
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
                        numThreads = 2,
                    ),
                    keywordsFile = "kws/keywords.txt",
                    keywordsScore = 2.0f,
                    keywordsThreshold = cfg.wakeSensitivity.coerceAtMost(0.25f),
                    numTrailingBlanks = 2,
                ),
            )

            val preRoll = FloatRingBuffer(PRE_ROLL_SAMPLES)
            // Keep a dedicated 2.5s continuous audio buffer so TitaNet-Small speaker verification
            // always receives the FULL spoken wake phrase (never drained by KWS startup).
            val verifyBuffer = FloatRingBuffer(SAMPLE_RATE * 5 / 2)
            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)
            var seen = 0L
            var lastSpeech = Long.MIN_VALUE / 2
            var lastTriggerMs = 0L
            var silencedSinceMs = 0L

            while (!stopFlag) {
                if (pausedForTurn) {
                    stream?.release()
                    stream = null
                    vad.reset()
                    preRoll.clear()
                    verifyBuffer.clear()
                    _statusDetail.value = "Paused during active turn"
                    Thread.sleep(80)
                    continue
                }

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(CHUNK_SAMPLES * 4)

                val recorder = listOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC,
                ).firstNotNullOfOrNull { src ->
                    runCatching {
                        val r = AudioRecord(
                            src,
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            maxOf(minBuf * 2, SAMPLE_RATE * 4),
                        )
                        if (r.state == AudioRecord.STATE_INITIALIZED) r else {
                            r.release()
                            null
                        }
                    }.getOrNull()
                }
                if (recorder == null) {
                    _lastError.value = "Microphone busy or unavailable."
                    _statusDetail.value = "Waiting for microphone…"
                    Thread.sleep(600)
                    continue
                }

                try {
                    recorder.startRecording()
                    if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        _lastError.value = "AudioRecord refused to start recording."
                        _statusDetail.value = "Mic blocked"
                        Thread.sleep(600)
                        continue
                    }
                    _lastError.value = null
                    _statusDetail.value = "Listening for \"$phrase\""
                    var silencedLogged = false
                    var lastDiagMs = 0L
                    var peakRms = 0f

                    while (!stopFlag && !pausedForTurn) {
                        val n = recorder.read(shortBuf, 0, shortBuf.size)
                        if (n <= 0) continue

                        val silenced = runCatching { recorder.activeRecordingConfiguration?.isClientSilenced == true }.getOrDefault(false)
                        if (silenced) {
                            if (!silencedLogged) {
                                silencedLogged = true
                                silencedSinceMs = System.currentTimeMillis()
                                _statusDetail.value = "Mic silenced by Android — auto-recovering…"
                                android.util.Log.w("VoxaWake", "AudioRecord silenced by Android")
                            } else if (System.currentTimeMillis() - silencedSinceMs > 3_000L) {
                                silencedSinceMs = System.currentTimeMillis()
                                break
                            }
                        } else if (silencedLogged) {
                            silencedLogged = false
                            silencedSinceMs = 0L
                            _statusDetail.value = "Listening for \"$phrase\""
                        }

                        var sumSq = 0.0
                        for (i in 0 until n) {
                            val s = shortBuf[i].toInt()
                            sumSq += s * s
                            floatBuf[i] = s / 32768f
                        }
                        val rms = kotlin.math.sqrt(sumSq / n).toFloat()
                        if (rms > peakRms) peakRms = rms
                        // Pass clean, undistorted 16 kHz floats straight to Silero VAD & zipformer KWS.
                        // Frame-by-frame software AGC previously caused rapid gain pumping between
                        // 32 ms chunks and destroyed acoustic features for the keyword spotter.
                        val chunk = if (n == floatBuf.size) floatBuf.copyOf() else floatBuf.copyOf(n)

                        seen += n
                        vad.acceptWaveform(chunk)
                        val speech = vad.isSpeechDetected()
                        while (!vad.empty()) vad.pop()
                        preRoll.push(chunk)
                        verifyBuffer.push(chunk)
                        if (speech) lastSpeech = seen

                        val nowDiag = System.currentTimeMillis()
                        if (speech && nowDiag - lastDiagMs > 1_200L) {
                            lastDiagMs = nowDiag
                            android.util.Log.d("VoxaWake", "VAD speech rms=${rms.toInt()} peak=${peakRms.toInt()} stream=${stream != null} silenced=$silenced")
                            peakRms = 0f
                        }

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
                                android.util.Log.i("VoxaWake", "KEYWORD TRIGGERED! phrase='$phrase'")
                                val wakeAudio = verifyBuffer.snapshot()
                                preRoll.clear()
                                verifyBuffer.clear()
                                val now = System.currentTimeMillis()
                                if (now - lastTriggerMs > 2_000L) {
                                    // Optional local speaker verification (TitaNet-Small) so other people's voices don't wake your phone
                                    val liveCfg = ConfigStore.load(applicationContext)
                                    if (liveCfg.speakerVerificationEnabled) {
                                        val verifier = VoxaApp.instance.controller.speakerVerifier
                                        if (verifier.isEnrolled() && verifier.isModelReady()) {
                                            val (ok, score) = verifier.verifySamples(wakeAudio)
                                            if (!ok) {
                                                _statusDetail.value = "Ignored non-owner voice (score ${"%.2f".format(score)})"
                                                activeStream.release()
                                                stream = null
                                                vad.reset()
                                                continue
                                            }
                                            _statusDetail.value = "Owner verified (${"%.2f".format(score)})"
                                        }
                                    }
                                    lastTriggerMs = now
                                    pausedForTurn = true
                                    activeStream.release()
                                    stream = null
                                    vad.reset()
                                    _statusDetail.value = "Wake phrase heard!"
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
        } catch (t: Throwable) {
            _lastError.value = "Wake engine error: ${t.javaClass.simpleName}: ${t.message}"
            _statusDetail.value = "Error"
        } finally {
            stream?.release()
            vad?.release()
            kws?.release()
        }
    }

    private fun onWakeDetected() {
        // Wake the screen briefly on lock screen so the overlay actually displays immediately
        runCatching {
            val pm = getSystemService(android.os.PowerManager::class.java)
            @Suppress("DEPRECATION")
            val wl = pm?.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "voxa:wake_screen",
            )
            wl?.acquire(6_000L)
        }
        val locked = runCatching {
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        mainHandler.post {
            val svc = VoxaVoiceInteractionService.instance
            if (svc != null && svc.showOverlay(fromKeyguard = locked, autoListen = true)) {
                return@post
            }
            // Fallback when Voxa is not yet bound as the system Default Digital Assistant
            val launch = Intent(applicationContext, MainActivity::class.java).apply {
                action = Intent.ACTION_VOICE_COMMAND
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            runCatching { startActivity(launch) }
                .onFailure {
                    _lastError.value = "Wake heard, but Android blocked overlay. Set Voxa as Default Digital Assistant."
                    WakeWordService.resumeAfterTurn()
                }
        }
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
        val out = snapshot()
        clear()
        return out
    }

    fun snapshot(): FloatArray {
        val out = FloatArray(size)
        for (i in 0 until size) {
            out[i] = buf[(start + i) % buf.size]
        }
        return out
    }

    fun clear() {
        start = 0
        size = 0
    }
}
