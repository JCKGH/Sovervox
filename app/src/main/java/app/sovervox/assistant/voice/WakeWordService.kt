package app.sovervox.assistant.voice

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
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.sovervox.assistant.SovervoxApp
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.system.TimerScheduler
import app.sovervox.assistant.ui.MainActivity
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
 * - One long-lived AudioRecord survives screen-off/on and lock/unlock: transitions only reset the
 *   VAD/KWS stream state (recreating the recorder mid-utterance used to swallow the first phrase,
 *   and a recorder opened while the panel is off comes back silenced on Android 14+).
 * - On a trigger the display is woken through PowerManager.wakeUp() before the assist window is
 *   created, so the overlay shows over the keyguard without the user touching the screen.
 * - Silero VAD gates the KWS model so CPU/battery stay low in quiet rooms, with a 1-second ring pre-roll
 *   so short leading words like "Hey" are never clipped.
 * - Pauses microphone capture immediately when Voxa's active voice turn starts (no dead-air recorder fight)
 *   and resumes automatically once the turn completes.
 */
class WakeWordService : Service() {
    companion object {
        private const val CHANNEL_ID = "sovervox_wake_word"
        private const val NOTIF_ID = 1001
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 512 // 32 ms (matches Silero VAD window)
        private const val PRE_ROLL_SAMPLES = SAMPLE_RATE // 1 second pre-roll
        private const val HANGOVER_SAMPLES = SAMPLE_RATE * 3 / 2 // 1.5 second hangover after speech
        // Time for the panel to actually come up before the assist window is attached
        private const val WAKE_DISPLAY_SETTLE_MS = 220L
        // How often the loop re-checks whether another app is capturing; short enough to notice the
        // other app finishing, long enough to keep the AudioService query off the audio thread.
        private const val OTHER_CLIENT_POLL_MS = 250L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _statusDetail = MutableStateFlow("Off")
        val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()

        private val handoff = WakeHandoff(SystemClock::elapsedRealtime)

        fun pauseForActiveTurn() {
            handoff.reserve()
        }

        fun resumeAfterTurn() {
            handoff.consume()
        }

        private const val ACTION_ENSURE = "app.sovervox.assistant.action.ENSURE_WAKE_LISTENING"

        /** Used only from eligible lifecycle callbacks. A saved preference, not merely a role, opts in. */
        fun ensureListening(ctx: Context) {
            if (ConfigStore.load(ctx).wakeWordEnabled) requestStart(ctx, ensure = true)
        }

        // Explicit settings changes still reload the phrase and sensitivity.
        fun start(ctx: Context) = requestStart(ctx, ensure = false)

        private fun requestStart(ctx: Context, ensure: Boolean) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                _lastError.value = "Microphone permission not granted."
                _statusDetail.value = "Needs microphone permission"
                return
            }
            if (!ensure || !_running.value) {
                _lastError.value = null
                _statusDetail.value = "Starting…"
            }
            val intent = Intent(ctx, WakeWordService::class.java).apply { if (ensure) action = ACTION_ENSURE }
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
    private var wakeCpuLock: android.os.PowerManager.WakeLock? = null
    private var screenWakeLock: android.os.PowerManager.WakeLock? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    /** Set by screen-transition broadcasts: reset VAD/KWS stream state but keep AudioRecord alive. */
    @Volatile
    private var resetStreamRequested = false
    /** Set when a Bluetooth/audio route changes so the wake recorder reopens on the pinned phone mic. */
    @Volatile
    private var captureRouteResetRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A start request may be queued when the user switches listening off.
        val cfg = ConfigStore.load(applicationContext)
        if (!cfg.wakeWordEnabled) {
            _lastError.value = null
            _statusDetail.value = "Off"
            stopSelf()
            return START_NOT_STICKY
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _lastError.value = "Microphone permission not granted."
            _statusDetail.value = "Needs microphone permission"
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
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
        // Update, assistant bind and Activity resume can arrive together. The service's main thread
        // serializes these commands; only explicit reconfiguration may replace a healthy worker.
        if (intent?.action == ACTION_ENSURE && worker?.isAlive == true) return START_STICKY
        // Acquire a partial CPU wakelock so Android/Doze never freezes or starves the wake-word
        // AudioRecord thread while the screen is off / locked (same pattern as Robot's Listener).
        acquireCpuWakeLock()
        registerScreenStateReceiver()
        registerAudioDeviceCallback()
        // Always restart worker so updated wake phrase / sensitivity take effect immediately
        stopFlag = true
        worker?.interrupt()
        worker?.join(400)
        stopFlag = false
        worker = Thread(::listenLoop, "sovervox-wake-word").apply {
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
        unregisterAudioDeviceCallback()
        unregisterScreenStateReceiver()
        releaseCpuWakeLock()
        runCatching { screenWakeLock?.let { if (it.isHeld) it.release() } }
        screenWakeLock = null
        _running.value = false
        _statusDetail.value = "Off"
        super.onDestroy()
    }

    private fun acquireCpuWakeLock() {
        runCatching {
            val existing = wakeCpuLock
            if (existing?.isHeld == true) return
            val pm = getSystemService(android.os.PowerManager::class.java) ?: return
            wakeCpuLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "sovervox:wake_listener").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseCpuWakeLock() {
        runCatching {
            wakeCpuLock?.let { if (it.isHeld) it.release() }
            wakeCpuLock = null
        }
    }

    private fun registerScreenStateReceiver() {
        if (screenReceiver != null) return
        val recv = object : BroadcastReceiver() {
            // On screen-off / screen-on / unlock transitions we do NOT drop the KWS stream if speech
            // is actively in progress; only log the state change so an utterance spoken right as the
            // screen wakes/sleeps is never cut in half.
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                if (app.sovervox.assistant.BuildConfig.DEBUG) {
                    android.util.Log.d("SovervoxWake", "Screen state changed ($action) — keeping AudioRecord & KWS stream uninterrupted")
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            ContextCompat.registerReceiver(this, recv, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiver = recv
        }
    }

    private fun unregisterScreenStateReceiver() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
    }

    /**
     * Keeps the always-on wake recorder on the phone's built-in microphone while a Bluetooth
     * headset/car is connected. Without this, opening the continuous AudioRecord can make Android
     * route capture through the remote HFP microphone (SCO), which tears down A2DP on older car head
     * units and leaves the wake listener on a route the headset is not feeding.
     *
     * Route the AudioRecord itself: Android 17's AudioService rejects a bare built-in mic in
     * setCommunicationDevice() ("invalid device ... role:input type:mic").
     */
    private fun pinRecorderToBuiltinMic(recorder: AudioRecord, source: Int) {
        val am = runCatching { getSystemService(AudioManager::class.java) }.getOrNull() ?: return
        // Never fight telephony while a call is active.
        if (am.mode != AudioManager.MODE_NORMAL) return
        // Only pin when Bluetooth audio is connected: without a headset/car, Android's normal
        // input selection (including wired/USB mics) should be left alone.
        if (!AudioRoute.hasBluetoothAudio(applicationContext)) return
        val builtin = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }.getOrNull() ?: return
        val ok = runCatching { recorder.setPreferredDevice(builtin) }.getOrDefault(false)
        android.util.Log.i(
            "SovervoxWake",
            "Capture preferred device -> built-in mic ok=$ok source=${sourceLabel(source)}",
        )
    }

    private fun registerAudioDeviceCallback() {
        if (audioDeviceCallback != null) return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (addedDevices.any { AudioRoute.isBluetoothAudio(it.type) }) onExternalAudioRouteChanged("added")
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { AudioRoute.isBluetoothAudio(it.type) }) onExternalAudioRouteChanged("removed")
            }
        }
        runCatching {
            val am = getSystemService(AudioManager::class.java) ?: return
            am.registerAudioDeviceCallback(cb, android.os.Handler(android.os.Looper.getMainLooper()))
            audioDeviceCallback = cb
        }
    }

    private fun unregisterAudioDeviceCallback() {
        val cb = audioDeviceCallback ?: return
        audioDeviceCallback = null
        runCatching { getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(cb) }
    }

    private fun onExternalAudioRouteChanged(change: String) {
        android.util.Log.i("SovervoxWake", "Bluetooth audio route $change — reopening wake capture on built-in mic")
        if (!handoff.pending && !stopFlag) captureRouteResetRequested = true
    }

    @SuppressLint("MissingPermission")
    private fun listenLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        val cfg = ConfigStore.load(applicationContext)
        val phrase = cfg.wakePhrase.ifBlank { "Hey Sovervox" }
        // Build keyword lines including common phonetic/ASR variants so rare names like
        // "Hey Voxa" or "Hey Graphene" trigger reliably across accents and speakers.
        val variants = WakePhraseEncoder.expandVariants(phrase)
        // Short 2-word wake phrases need a more responsive KWS frontier than long ones: tune the
        // preset sensitivity down (and the keyword boost up) before handing it to sherpa-onnx.
        val tuning = WakeTuning.forSensitivity(cfg.wakeSensitivity)
        android.util.Log.i(
            "SovervoxWake",
            "KWS tuning: sensitivity=${cfg.wakeSensitivity} threshold=${"%.3f".format(tuning.threshold)} boost=${"%.2f".format(tuning.boost)}",
        )
        val keywordLines = runCatching {
            WakePhraseEncoder.buildKeywordLines(
                assets = assets,
                rawPhrases = variants.joinToString("\n"),
                boost = tuning.boost,
                threshold = tuning.threshold,
            )
        }.onFailure { err ->
            _lastError.value = "Wake phrase encoding error: ${err.message}"
            _statusDetail.value = "Encoding error"
        }.getOrDefault("")

        if (keywordLines.isBlank()) {
            _lastError.value = "Could not encode wake phrase '$phrase'. Try plain English words like 'Hey Sovervox'."
            _statusDetail.value = "Invalid wake phrase"
            stopSelf()
            return
        }
        if (app.sovervox.assistant.BuildConfig.DEBUG) {
            android.util.Log.i("SovervoxWake", "Wake loop starting: phrase='$phrase' variants=${variants.size} lines=${keywordLines.replace("\n", " | ")}")
        }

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
                    keywordsScore = tuning.boost,
                    keywordsThreshold = tuning.threshold,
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
            // Last frame that was speech OR clearly above the room floor; the hangover follows this
            // so a level-opened stream lives long enough to actually decode a phrase.
            var lastEnergy = Long.MIN_VALUE / 2
            // Constant gain for the current KWS stream only; 1 = leave the audio alone.
            var streamGain = 1f
            var lastTriggerMs = 0L
            // Raw mic first, not VOICE_RECOGNITION: the voice-recognition path runs the platform's
            // close-talk noise suppression and AGC, which strips most of a phrase said from the
            // far side of a room. The silence ladder still swaps to VOICE_RECOGNITION if Android
            // silences the raw stream.
            var preferMic = true
            // Slow room-noise estimate for the level gate below; deliberately not a gain.
            var noiseFloor = 180f

            // Another app capturing (keyboard dictation, recorder, call app) silences us. Restarting our
            // recorder re-arbitrates audio policy and silences *that* app instead, so a keyboard voice
            // input dies after a second or two. Only recover when nobody else is capturing.
            var otherRecCheckedMs = 0L
            var otherRecActive = false
            fun otherAppRecording(ownSessionId: Int): Boolean {
                val now = SystemClock.elapsedRealtime()
                if (now - otherRecCheckedMs < OTHER_CLIENT_POLL_MS) return otherRecActive
                otherRecCheckedMs = now
                otherRecActive = runCatching {
                    val am = getSystemService(AudioManager::class.java) ?: return@runCatching false
                    MicSilenceRecovery.otherClientRecording(
                        am.activeRecordingConfigurations.map { it.clientAudioSessionId },
                        ownSessionId,
                    )
                }.getOrDefault(false)
                return otherRecActive
            }

            while (!stopFlag) {
                if (handoff.pending) {
                    // Watchdog: if whatever paused the listener already finished and forgot to
                    // resume it, un-pause instead of staying deaf until the next overlay show.
                    if (handoff.releaseIfAbandoned {
                        val st = runCatching { SovervoxApp.instance.controller.state.value }.getOrNull()
                        val stillBusy = st != null && (st.busy || st.listening || st.speaking ||
                            st.pendingConfirmation != null || st.pendingUnlock != null)
                        !stillBusy && !SovervoxVoiceInteractionService.sessionVisible
                    }) {
                        android.util.Log.w("SovervoxWake", "Wake listener was left paused with no active turn — resuming")
                        continue
                    }
                    stream?.release()
                    stream = null
                    vad.reset()
                    preRoll.clear()
                    verifyBuffer.clear()
                    // Stream is already torn down while paused, so a queued screen-transition reset must
                    // not force another teardown the moment listening resumes (that ate the next phrase).
                    resetStreamRequested = false
                    captureRouteResetRequested = false
                    _statusDetail.value = "Paused during active turn"
                    Thread.sleep(80)
                    continue
                }

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(CHUNK_SAMPLES * 4)

                // VOICE_RECOGNITION gets the tuned voice path; MIC is the fallback (and is swapped in
                // automatically when Android keeps silencing the voice-recognition stream).
                val sources = if (preferMic) {
                    listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION)
                } else {
                    listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
                }
                var usedSource = sources.first()
                val recorder = sources.firstNotNullOfOrNull { src ->
                    runCatching {
                        val r = AudioRecord(
                            src,
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            maxOf(minBuf * 2, SAMPLE_RATE * 4),
                        )
                        if (r.state == AudioRecord.STATE_INITIALIZED) {
                            usedSource = src
                            r
                        } else {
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
                    // Pin before starting so Bluetooth connections never move the always-on listener
                    // onto a remote HFP route (which breaks A2DP on older car units).
                    pinRecorderToBuiltinMic(recorder, usedSource)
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
                    var silencedShared = false
                    var silencedSinceMs = 0L
                    var silencedEscalations = 0
                    var zeroSinceMs = 0L
                    var lastZeroRestartMs = 0L
                    var readFailures = 0
                    val readWindow = if (app.sovervox.assistant.BuildConfig.DEBUG) WakeReadWindow(SystemClock.elapsedRealtime()) else null
                    var lastDiagMs = 0L
                    var peakRms = 0f
                    var streamOpenedAtMs = 0L
                    resetStreamRequested = false
                    android.util.Log.i(
                        "SovervoxWake",
                        "Recorder open: source=${sourceLabel(usedSource)} routed=${recorder.routedDevice?.type} interactive=${isInteractive()} keyguard=${isKeyguardLocked()}",
                    )

                    while (!stopFlag && !handoff.pending) {
                        if (resetStreamRequested) {
                            resetStreamRequested = false
                            stream?.release()
                            stream = null
                            vad.reset()
                            // preRoll / verifyBuffer are deliberately kept: a phrase started just before
                            // the screen transition stays complete instead of being clipped.
                            android.util.Log.d("SovervoxWake", "Reset KWS stream after screen transition (AudioRecord kept alive)")
                        }
                        if (captureRouteResetRequested) {
                            // A headset/car connected or disconnected: reopen the recorder under the
                            // built-in-mic pin instead of keeping an active route that may not feed audio.
                            captureRouteResetRequested = false
                            android.util.Log.i("SovervoxWake", "Capture route changed — reopening AudioRecord on built-in mic")
                            stream?.release()
                            stream = null
                            vad.reset()
                            preRoll.clear()
                            verifyBuffer.clear()
                            break
                        }
                        val n = recorder.read(shortBuf, 0, shortBuf.size)
                        if (n <= 0) {
                            readFailures++
                            android.util.Log.w("SovervoxWake", "AudioRecord.read returned $n (failures=$readFailures) — reopening recorder")
                            if (readFailures >= 2) {
                                readFailures = 0
                                preferMic = !preferMic
                                android.util.Log.w("SovervoxWake", "Repeated read failures — retrying with source=${sourceLabel(if (preferMic) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION)}")
                            }
                            Thread.sleep(150)
                            break
                        }
                        readFailures = 0

                        val silenced = runCatching { recorder.activeRecordingConfiguration?.isClientSilenced == true }.getOrDefault(false)
                        val nowSilence = System.currentTimeMillis()
                        if (silenced) {
                            val sharedWith = otherAppRecording(recorder.audioSessionId)
                            if (!silencedLogged) {
                                silencedLogged = true
                                silencedShared = sharedWith
                                silencedSinceMs = nowSilence
                                _statusDetail.value = if (sharedWith) {
                                    "Mic in use by another app — wake paused"
                                } else {
                                    "Mic silenced by Android — auto-recovering…"
                                }
                                android.util.Log.w(
                                    "SovervoxWake",
                                    "AudioRecord silenced by Android (source=${sourceLabel(usedSource)} shared=$sharedWith interactive=${isInteractive()} keyguard=${isKeyguardLocked()})",
                                )
                            } else {
                                if (sharedWith && !silencedShared) {
                                    // Explaining the silencing with someone else's capture means the ladder
                                    // state from the previous arbitration no longer applies: start over so
                                    // we don't rebuild (and steal) right after it finishes.
                                    silencedShared = true
                                    silencedEscalations = 0
                                    _statusDetail.value = "Mic in use by another app — wake paused"
                                    android.util.Log.i("SovervoxWake", "Another app is capturing — holding the listener deaf until it finishes")
                                } else if (!sharedWith && silencedShared) {
                                    silencedShared = false
                                    silencedSinceMs = nowSilence
                                    _statusDetail.value = "Mic silenced by Android — auto-recovering…"
                                    android.util.Log.i("SovervoxWake", "Other capture finished — resuming silence recovery")
                                }
                                when (MicSilenceRecovery.decide(nowSilence - silencedSinceMs, silencedEscalations, sharedWith)) {
                                    MicSilenceRecovery.Action.WAIT -> Unit
                                    MicSilenceRecovery.Action.SOFT_RESTART -> {
                                        silencedSinceMs = nowSilence
                                        silencedEscalations++
                                        // Cheap recovery first: restart the running recorder instead of
                                        // allocating a new AudioRecord (a fresh one starts silenced again).
                                        android.util.Log.w("SovervoxWake", "Mic still silenced — soft restart #$silencedEscalations")
                                        runCatching { recorder.stop() }
                                        stream?.release()
                                        stream = null
                                        vad.reset()
                                        preRoll.clear()
                                        runCatching { recorder.startRecording() }
                                        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                                            android.util.Log.w("SovervoxWake", "Soft restart failed — rebuilding recorder")
                                            break
                                        }
                                    }
                                    MicSilenceRecovery.Action.REBUILD_WITH_OTHER_SOURCE -> {
                                        silencedSinceMs = nowSilence
                                        preferMic = !preferMic
                                        android.util.Log.w("SovervoxWake", "Mic silenced twice — rebuilding recorder with source=${sourceLabel(if (preferMic) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION)}")
                                        stream?.release()
                                        stream = null
                                        vad.reset()
                                        Thread.sleep(300)
                                        break
                                    }
                                }
                            }
                        } else if (silencedLogged) {
                            silencedLogged = false
                            silencedShared = false
                            silencedSinceMs = 0L
                            silencedEscalations = 0
                            _statusDetail.value = "Listening for \"$phrase\""
                            android.util.Log.i("SovervoxWake", "Mic unsilenced — wake detection active again")
                        }

                        var sumSq = 0.0
                        for (i in 0 until n) {
                            val s = shortBuf[i].toInt()
                            sumSq += s * s
                            floatBuf[i] = s / 32768f
                        }
                        val rms = kotlin.math.sqrt(sumSq / n).toFloat()
                        if (rms > peakRms) peakRms = rms
                        // A live mic never gives exact digital zero (there is always LSB noise). All-zero
                        // samples mean the HAL is feeding us a dead/silenced stream even when Android
                        // does not flag isClientSilenced — nudge it with a restart.
                        val nowZero = System.currentTimeMillis()
                        if (rms == 0f) {
                            if (zeroSinceMs == 0L) zeroSinceMs = nowZero
                            // While another app is capturing, a zero stream is expected: a restart here
                            // would take the mic back off that app mid-sentence.
                            else if (nowZero - zeroSinceMs > 3_000L && nowZero - lastZeroRestartMs > 5_000L && !otherAppRecording(recorder.audioSessionId)) {
                                lastZeroRestartMs = nowZero
                                zeroSinceMs = 0L
                                android.util.Log.w("SovervoxWake", "Mic stream delivering pure digital silence — restarting recorder")
                                runCatching { recorder.stop() }
                                stream?.release()
                                stream = null
                                vad.reset()
                                preRoll.clear()
                                runCatching { recorder.startRecording() }
                                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) break
                            }
                        } else {
                            zeroSinceMs = 0L
                        }
                        // Pass clean, undistorted 16 kHz floats straight to Silero VAD & zipformer KWS.
                        // Frame-by-frame software AGC previously caused rapid gain pumping between
                        // 32 ms chunks and destroyed acoustic features for the keyword spotter.
                        val chunk = if (n == floatBuf.size) floatBuf.copyOf() else floatBuf.copyOf(n)

                        seen += n
                        vad.acceptWaveform(chunk)
                        val speech = vad.isSpeechDetected()
                        readWindow?.read(SystemClock.elapsedRealtime(), n, rms, speech, silenced)?.let { w ->
                            val inputType = runCatching { recorder.routedDevice?.type }.getOrNull()
                            android.util.Log.d("SovervoxWake", "Wake input $w interactive=${isInteractive()} keyguard=${isKeyguardLocked()} inputType=$inputType")
                        }
                        while (!vad.empty()) vad.pop()
                        preRoll.push(chunk)
                        verifyBuffer.push(chunk)
                        if (speech) lastSpeech = seen

                        // Far-field speech can sit under Silero's near-talk threshold, so a slow
                        // room-noise floor also opens the KWS stream. Level is read, never gained:
                        // per-frame AGC would pump the features the zipformer matches against.
                        // Only room-tone frames move the floor; a phrase or a door slam must not
                        // drag it up and hide the next quiet syllable.
                        if (!speech && WakeLevelGate.shouldTrack(rms, noiseFloor)) {
                            noiseFloor = WakeLevelGate.nextFloor(noiseFloor, rms)
                        }
                        val loudForKws = WakeLevelGate.isLoud(rms, noiseFloor)
                        if (speech || loudForKws) lastEnergy = seen

                        val nowDiag = System.currentTimeMillis()
                        if (speech && nowDiag - lastDiagMs > 1_200L) {
                            lastDiagMs = nowDiag
                            if (app.sovervox.assistant.BuildConfig.DEBUG) {
                                android.util.Log.d("SovervoxWake", "VAD speech rms=${rms.toInt()} peak=${peakRms.toInt()} stream=${stream != null} silenced=$silenced")
                            }
                            peakRms = 0f
                        }

                        if ((speech || loudForKws) && stream == null) {
                            // A constant gain for the life of this stream (never per-frame), so the
                            // zipformer sees near-field-sized amplitudes for a far-field phrase
                            // without the pumping that made us drop AGC. Only applied when the level
                            // gate opened it: if Silero already called it speech the level is fine.
                            streamGain = if (speech) 1f else WakeLevelGate.kwsGain(noiseFloor)
                            if (!speech && app.sovervox.assistant.BuildConfig.DEBUG) {
                                android.util.Log.d(
                                    "SovervoxWake",
                                    "KWS stream opened above the room floor (rms=${rms.toInt()} floor=${noiseFloor.toInt()} gain=${"%.1f".format(streamGain)} source=${sourceLabel(usedSource)})",
                                )
                            }
                            stream = kws.createStream(keywordLines)
                            streamOpenedAtMs = System.currentTimeMillis()
                            stream.acceptWaveform(WakeLevelGate.amplify(preRoll.drain(), streamGain), SAMPLE_RATE)
                        } else if (stream != null) {
                            stream.acceptWaveform(WakeLevelGate.amplify(chunk, streamGain), SAMPLE_RATE)
                        }

                        val activeStream = stream
                        if (activeStream != null) {
                            var triggered = false
                            var triggeredKw = ""
                            while (kws.isReady(activeStream)) {
                                kws.decode(activeStream)
                                val kw = kws.getResult(activeStream).keyword
                                if (kw.isNotBlank()) {
                                    kws.reset(activeStream)
                                    triggeredKw = kw
                                    triggered = true
                                }
                            }
                            val nowLoopMs = System.currentTimeMillis()
                            if (triggered) {
                                if (app.sovervox.assistant.BuildConfig.DEBUG) {
                                    android.util.Log.i(
                                        "SovervoxWake",
                                        "KEYWORD TRIGGERED! phrase='$phrase' kw='$triggeredKw' peakRms=${peakRms.toInt()} interactive=${isInteractive()} keyguard=${isKeyguardLocked()} silenced=$silenced source=${sourceLabel(usedSource)}",
                                    )
                                }
                                val wakeAudio = verifyBuffer.snapshot()
                                preRoll.clear()
                                verifyBuffer.clear()
                                if (nowLoopMs - lastTriggerMs > 2_000L) {
                                    // Optional local speaker verification (TitaNet-Small) so other people's voices don't wake your phone
                                    val liveCfg = ConfigStore.load(applicationContext)
                                    if (liveCfg.speakerVerificationEnabled) {
                                        val verifier = SovervoxApp.instance.controller.speakerVerifier
                                        if (verifier.isEnrolled() && verifier.isModelReady()) {
                                            val (ok, score) = verifier.verifySamples(wakeAudio)
                                            if (app.sovervox.assistant.BuildConfig.DEBUG) {
                                                android.util.Log.i(
                                                    "SovervoxWake",
                                                    "Owner voiceprint check: ok=$ok score=${"%.3f".format(score)} audioSamples=${wakeAudio.size} keyguard=${isKeyguardLocked()}",
                                                )
                                            }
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
                                    lastTriggerMs = nowLoopMs
                                    pauseForActiveTurn()
                                    activeStream.release()
                                    stream = null
                                    vad.reset()
                                    _statusDetail.value = "Wake phrase heard!"
                                    onWakeDetected()
                                    break
                                }
                            } else if ((!speech && seen - maxOf(lastSpeech, lastEnergy) > HANGOVER_SAMPLES) || (nowLoopMs - streamOpenedAtMs > 8_000L)) {
                                // Also cap any single KWS stream at 8s so continuous room noise / TV
                                // never lets the zipformer beam drift stale and ignore "Hey Voxa"!
                                // The hangover counts level as well as VAD, or a stream opened by a
                                // far-field phrase would be torn down on the very next frame.
                                activeStream.release()
                                stream = null
                                streamGain = 1f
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
        // Turn the panel on *before* the assist window is created. showSession() while the display is
        // dozing makes Android drop FLAG_TURN_SCREEN_ON, so the overlay stays invisible behind the
        // keyguard and the user has to touch the screen and repeat the phrase.
        val wasInteractive = isInteractive()
        val locked = isKeyguardLocked()
        if (!wasInteractive || locked) wakeScreen()

        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val delay = if (wasInteractive) 0L else WAKE_DISPLAY_SETTLE_MS
        mainHandler.postDelayed({
            val svc = SovervoxVoiceInteractionService.instance
            if (svc != null && svc.showOverlay(fromKeyguard = locked, autoListen = true)) {
                // Belt and braces: the panel must really be interactive once the window exists.
                if (!isInteractive()) {
                    wakeScreen()
                    mainHandler.postDelayed({ if (!isInteractive()) wakeScreen() }, 350L)
                }
                return@postDelayed
            }
            // Fallback when Sovervox is not yet bound as the system Default Digital Assistant.
            // Mark this as a wake-word fallback so it keeps the normal lock-screen speech settings
            // (not the headset-triggered force-voice override) and skips the popup handoff delay.
            val launch = Intent(applicationContext, MainActivity::class.java).apply {
                action = Intent.ACTION_VOICE_COMMAND
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
                putExtra(MainActivity.EXTRA_ASSIST_FALLBACK, true)
                putExtra(MainActivity.EXTRA_FORCE_VOICE_OUTPUT, false)
            }
            runCatching { startActivity(launch) }
                .onFailure {
                    _lastError.value = "Wake heard, but Android blocked overlay. Set Sovervox as Default Digital Assistant."
                    WakeWordService.resumeAfterTurn()
                }
        }, delay)
    }

    private fun isInteractive(): Boolean =
        runCatching { getSystemService(PowerManager::class.java)?.isInteractive ?: true }.getOrDefault(true)

    private fun isKeyguardLocked(): Boolean =
        runCatching { getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true }.getOrDefault(false)

    /**
     * Wakes the display with the supported PowerManager API (the deprecated SCREEN_BRIGHT_WAKE_LOCK
     * constants are unreliable on Android 14+), then holds the panel awake briefly so the session
     * window can attach; the session's own FLAG_KEEP_SCREEN_ON takes over after that.
     */
    private fun wakeScreen() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        // PowerManager.wakeUp() is the supported API for turning the panel on from a service, but this
        // SDK stub jar does not export it, so call it reflectively; the wake lock below is the fallback.
        runCatching {
            PowerManager::class.java
                .getMethod("wakeUp", Long::class.javaPrimitiveType, String::class.java)
                .invoke(pm, SystemClock.uptimeMillis(), "sovervox:wake_word")
        }.onFailure { android.util.Log.w("SovervoxWake", "PowerManager.wakeUp unavailable: ${it.message}") }
        runCatching {
            screenWakeLock?.let { if (it.isHeld) it.release() }
            @Suppress("DEPRECATION")
            screenWakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "sovervox:wake_screen",
            ).apply {
                setReferenceCounted(false)
                acquire(10_000L)
            }
        }
    }

    private fun sourceLabel(src: Int): String = when (src) {
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        else -> src.toString()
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
            .setContentTitle("Sovervox listening locally")
            .setContentText("Say \"${phrase.ifBlank { "Hey Sovervox" }}\" — audio stays on device")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}

class WakeWordBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // Delivery of a package broadcast alone is not permission to start a microphone.
                // Only try for the user's selected voice-interaction service; Android still enforces FGS access.
                val us = android.content.ComponentName(context, SovervoxVoiceInteractionService::class.java)
                if (android.service.voice.VoiceInteractionService.isActiveService(context, us)) {
                    WakeWordService.ensureListening(context)
                }
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                WakeWordService.ensureListening(context)
                // Restore timers only on boot, never because an app update happened.
                runCatching { TimerScheduler.restore(context.applicationContext) }
            }
        }
    }
}

/**
 * Sensitivity → concrete KWS frontier for short 2-word wake phrases ("Hey Vox").
 *
 * The stored preset is scaled down before it reaches sherpa-onnx because a 2-word phrase produces a
 * much weaker partial-phrase score than a long one, so the raw preset left clear utterances below the
 * threshold (live Pixel logs: clear "Hey Vox" at rms=324..1082 never crossed 0.25f). If the owner
 * voiceprint is enabled it still filters false positives afterwards, so the extra sensitivity is safe.
 *
 * Legacy saved values keep working: the threshold is scaled from whatever was stored, so 0.25 → 0.1875,
 * 0.35 → 0.25, 0.18 → 0.135, and the result is clamped to 0.12..0.25 so no preset can go wild.
 */
internal object WakeTuning {
    private const val SCALE = 0.75f
    private const val MIN_THRESHOLD = 0.12f
    private const val MAX_THRESHOLD = 0.25f
    private const val DEFAULT_BOOST = 2.2f

    internal data class Tuning(val threshold: Float, val boost: Float)

    // High, Balanced (default), Strict — only the boost follows the nearest preset; the threshold is
    // always scaled directly off the stored value so legacy saves convert predictably.
    private val presets = listOf(
        Tuning(0.14f, 2.3f),
        Tuning(0.18f, 2.2f),
        Tuning(0.25f, 2.0f),
    )

    fun forSensitivity(sensitivity: Float): Tuning {
        if (!sensitivity.isFinite() || sensitivity <= 0f) return Tuning(0.18f * SCALE, DEFAULT_BOOST)
        val boost = presets.minByOrNull { kotlin.math.abs(it.threshold - sensitivity) }?.boost ?: DEFAULT_BOOST
        return Tuning(
            threshold = (sensitivity * SCALE).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD),
            boost = boost,
        )
    }
}

/**
 * Recovery ladder for Android silencing the wake-word recorder (`isClientSilenced`), which happens on
 * Android 14+ after lock/screen-off handovers or when another client grabs the mic.
 *
 * Grace period first, then cheap in-place restarts of the same recorder, then a rebuild with the other
 * AudioSource. Extracted so the ladder is unit-tested instead of buried in the capture loop.
 */
internal object MicSilenceRecovery {
    const val GRACE_MS = 1_500L
    const val MAX_SOFT_RESTARTS = 2

    enum class Action { WAIT, SOFT_RESTART, REBUILD_WITH_OTHER_SOURCE }

    /**
     * True when a capture other than ours is active, so restarting ours would silence their app.
     *
     * Identity (UID/package) is hidden from the public [AudioRecordingConfiguration] API, so match
     * our own recording by its audio session id instead; when every entry is anonymized the capture
     * count is the only signal left.
     */
    fun otherClientRecording(activeSessions: List<Int>, ownSession: Int): Boolean {
        if (activeSessions.isEmpty()) return false
        if (ownSession > 0) {
            val others = activeSessions.filter { it != ownSession && it != AudioManager.AUDIO_SESSION_ID_GENERATE }
            if (others.isNotEmpty()) return true
            if (activeSessions.any { it == ownSession }) return false
        }
        return activeSessions.size > 1
    }

    fun decide(silencedForMs: Long, completedSoftRestarts: Int, otherClientRecording: Boolean = false): Action = when {
        // Someone else is speaking into another app (keyboard dictation, recorder): stay out of the way.
        otherClientRecording -> Action.WAIT
        silencedForMs < GRACE_MS -> Action.WAIT
        completedSoftRestarts < MAX_SOFT_RESTARTS -> Action.SOFT_RESTART
        else -> Action.REBUILD_WITH_OTHER_SOURCE
    }
}

/**
 * Level gate that lets the keyword spotter start on far-field speech Silero marks as non-speech.
 *
 * The floor follows room-tone frames only, so a phrase (or a door slam) cannot drag it up and hide
 * the next quiet syllable, and a genuinely noisy room still raises the gate instead of leaving the
 * spotter open permanently. Deliberately a gate, not a gain: AGC across 32 ms chunks was measured
 * to break the zipformer's features.
 */
internal object WakeLevelGate {
    const val MIN_FLOOR = 45f
    const val MAX_FLOOR = 1_200f
    private const val LOUD_FACTOR = 2.0f
    // A steady fan or road noise is room tone even when it is loud; only a spike well clear of the
    // floor counts as a transient worth ignoring.
    private const val TRACK_FACTOR = 6f

    fun isLoud(rms: Float, floor: Float): Boolean = rms > floor * LOUD_FACTOR

    // Far-field speech reaches the mic at a fraction of near-field amplitude, and the zipformer
    // was trained on near-field-sized input, so a quiet phrase is scored poorly even once the
    // gate has let it through. Lift the whole stream by one constant factor derived from the room
    // floor: constant, not per-frame, so the acoustic dynamics the model matches stay intact.
    const val KWS_TARGET_FLOOR = 1_200f
    const val KWS_MAX_GAIN = 8f

    fun kwsGain(floor: Float): Float =
        (KWS_TARGET_FLOOR / floor.coerceAtLeast(1f)).coerceIn(1f, KWS_MAX_GAIN)

    fun amplify(samples: FloatArray, gain: Float): FloatArray =
        if (gain == 1f) samples else FloatArray(samples.size) { (samples[it] * gain).coerceIn(-1f, 1f) }

    /** True for room-tone frames; a phrase or a transient must not pull the floor up. */
    fun shouldTrack(rms: Float, floor: Float): Boolean = rms < floor * TRACK_FACTOR

    fun nextFloor(floor: Float, rms: Float): Float = (floor * 0.97f + rms * 0.03f).coerceIn(MIN_FLOOR, MAX_FLOOR)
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
