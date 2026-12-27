package app.sovervox.assistant.voice

import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.sovervox.assistant.SovervoxApp
import app.sovervox.assistant.ui.AssistantOverlaySheet
import app.sovervox.assistant.ui.MainActivity
import app.sovervox.assistant.ui.VoxaTheme

/**
 * System-bound Default Digital Assistant service.
 * Invoked via corner swipe, long-press power button, lock screen voice trigger, or headset trigger.
 */
class SovervoxVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        instance = this
        WakeWordService.ensureListening(this)
    }

    override fun onShutdown() {
        instance = null
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        showOverlayDirect(fromKeyguard = true, autoListen = true)
    }

    /**
     * Opens the assistant overlay and requests `AssistStructure` + `Screenshot` of the underlying screen.
     *
     * On Android 17+ (`SDK >= 37`), `VoiceInteractionManagerService` rejects `SHOW_WITH_ASSIST` /
     * `SHOW_WITH_SCREENSHOT` on background self-triggers (`VIS self trigger not allowed`) unless the
     * assistant's UID is briefly in the foreground. When unlocked on Android 17+ and no photo is
     * already attached, we bounce through the zero-animation translucent [app.sovervox.assistant.ui.TrampolineActivity]
     * so Android delivers the underlying screen's text and screenshot reliably on wake-word triggers too!
     */
    fun showOverlay(
        fromKeyguard: Boolean = false,
        autoListen: Boolean = true,
        preservePhoto: Boolean = false,
        forceVoiceOutput: Boolean = false,
    ): Boolean {
        if (!fromKeyguard && !preservePhoto && android.os.Build.VERSION.SDK_INT >= 37) {
            val started = runCatching {
                startActivity(
                    app.sovervox.assistant.ui.TrampolineActivity.showSessionWithCaptureIntent(
                        applicationContext,
                        autoListen = autoListen,
                        preservePhoto = false,
                        forceVoiceOutput = forceVoiceOutput,
                    ),
                )
                true
            }.getOrDefault(false)
            if (started) return true
        }
        return showOverlayDirect(
            fromKeyguard = fromKeyguard,
            autoListen = autoListen,
            preservePhoto = preservePhoto,
            forceVoiceOutput = forceVoiceOutput,
        )
    }

    fun showOverlayDirect(
        fromKeyguard: Boolean = false,
        autoListen: Boolean = true,
        preservePhoto: Boolean = false,
        forceVoiceOutput: Boolean = false,
    ): Boolean = runCatching {
        val args = Bundle().apply {
            putBoolean("sovervox_keyguard", fromKeyguard)
            putBoolean("sovervox_auto_listen", autoListen)
            putBoolean("sovervox_preserve_photo", preservePhoto)
            putBoolean("sovervox_force_voice", forceVoiceOutput)
        }
        showSession(args, CAPTURE_SHOW_FLAGS)
        true
    }.getOrDefault(false)

    companion object {
        /**
         * `SHOW_WITH_ASSIST` (1) | `SHOW_WITH_SCREENSHOT` (2) | `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT` (256).
         * Flag 256 is ignored on Android 14–16 and required on Android 17+ for full screen text nodes.
         */
        const val CAPTURE_SHOW_FLAGS: Int =
            VoiceInteractionSession.SHOW_WITH_ASSIST or
                VoiceInteractionSession.SHOW_WITH_SCREENSHOT or
                VoiceInteractionSession.SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT

        @Volatile
        var instance: SovervoxVoiceInteractionService? = null

        /** True while any assistant sheet window is on screen; the wake listener stays paused then. */
        @Volatile
        var sessionVisible: Boolean = false
    }
}

class SovervoxSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = SovervoxSession(this)
}

/**
 * Floating assistant overlay session receiving Android's AssistStructure text and Screenshot bitmap.
 * Mirrors Robot's proven VoiceInteractionSession + Compose LifecycleOwner wiring.
 */
class SovervoxSession(ctx: Context) : VoiceInteractionSession(ctx), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val controller get() = SovervoxApp.instance.controller

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    override fun onCreateContentView(): View {
        window?.setOnCancelListener { hide() }
        window?.window?.let { w ->
            // SHOW_WHEN_LOCKED keeps the overlay above the keyguard, TURN_SCREEN_ON lights the panel
            // when the session is started by the wake word while the device is dozing.
            @Suppress("DEPRECATION")
            w.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
            @Suppress("DEPRECATION")
            w.setDecorFitsSystemWindows(false)
            @Suppress("DEPRECATION")
            w.navigationBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            w.statusBarColor = android.graphics.Color.TRANSPARENT
            w.isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            // The session window's soft-input mode is applied by the framework after this runs; re-apply
            // once attached so ADJUST_RESIZE sticks instead of the default pan.
            w.decorView.post {
                @Suppress("DEPRECATION")
                w.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED,
                )
            }
            w.decorView.setViewTreeLifecycleOwner(this)
            w.decorView.setViewTreeSavedStateRegistryOwner(this)
        }
        return ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@SovervoxSession)
            setViewTreeSavedStateRegistryOwner(this@SovervoxSession)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycleRegistry))
            setContent {
                VoxaTheme {
                    AssistantOverlaySheet(
                        controller = controller,
                        onDismiss = { hide() },
                        onOpenFull = {
                            // Plain startActivity, NOT startAssistantActivity: the assistant task
                            // dies with hide(), which would take the freshly opened app with it.
                            val lockedNow = runCatching {
                                this@SovervoxSession.context
                                    .getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
                            }.getOrDefault(false)
                            runCatching {
                                this@SovervoxSession.context.startActivity(
                                    Intent(this@SovervoxSession.context, MainActivity::class.java).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                        if (lockedNow) putExtra(MainActivity.EXTRA_DISMISS_KEYGUARD, true)
                                    },
                                )
                            }
                            hide()
                        },
                    )
                }
            }
        }
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val decor = window?.window?.decorView ?: return
        outInsets.contentInsets.top = 0
        outInsets.contentInsets.bottom = 0
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_FRAME
        if (decor.height > 0) {
            outInsets.touchableRegion.set(0, 0, decor.width, decor.height)
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        SovervoxVoiceInteractionService.sessionVisible = true
        if (app.sovervox.assistant.BuildConfig.DEBUG) {
            android.util.Log.d("SovervoxWake", "Session onShow interactive=${context.getSystemService(android.os.PowerManager::class.java)?.isInteractive}")
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        window?.window?.let { w ->
            @Suppress("DEPRECATION")
            w.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
            // VoiceInteractionWindow defaults to ADJUST_PAN. Panning plus imePadding doubles the
            // lift and leaves a tall empty strip between the composer and the keyboard; with
            // ADJUST_NOTHING the window stays put and the inset padding alone positions the sheet.
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val preservePhoto = args?.getBoolean("sovervox_preserve_photo", false) ?: false
        // Refresh the setting first: if screen reading was switched off, drop the previous context
        // instead of letting a stale snapshot ride along with the next turn.
        controller.refreshScreenAccessState()
        if (!preservePhoto || !controller.screenReadingOn()) {
            controller.clearScreenContext(keepAttachedPhoto = preservePhoto)
            controller.markAwaitingScreenCapture()
        }
        // Both assistant screen-reading switches default to OFF on GrapheneOS; surface that here so
        // the popup can explain and link to the settings instead of silently failing to see anything.
        // A headset/car voice trigger also asks to be spoken to even when the phone is locked.
        controller.beginVoiceSession(forceVoiceOutput = args?.getBoolean("sovervox_force_voice", false) ?: false)
        val autoListen = args?.getBoolean("sovervox_auto_listen", true) ?: true
        if (autoListen && controller.speech.hasRecordPermission()) {
            controller.startVoiceTurn()
        }
        controller.setIntentLauncher { intent ->
            runCatching {
                startAssistantActivity(intent)
            }.onFailure {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
    }

    override fun onHide() {
        SovervoxVoiceInteractionService.sessionVisible = false
        if (app.sovervox.assistant.BuildConfig.DEBUG) android.util.Log.d("SovervoxWake", "Session onHide")
        window?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller.setIntentLauncher(null)
        controller.exitCameraMode()
        // A reply still in flight survives dismissal: hiding used to cancel it, so any turn that
        // outlived the idle timer vanished with no answer. Only stop for listening or idle.
        val st = controller.state.value
        if (st.listening || !st.busy) controller.stopCurrent()
        // Keep any explicitly attached camera/gallery photo across hide so it survives capture handoff
        controller.clearScreenContext(keepAttachedPhoto = true)
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
        super.onHide()
    }

    override fun onDestroy() {
        SovervoxVoiceInteractionService.sessionVisible = false
        controller.endVoiceSession()
        controller.clearScreenContext()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    override fun onHandleAssist(state: AssistState) {
        val structure = state.assistStructure ?: return
        var assistBlocked = false
        val pieces = ArrayList<String>()
        fun walk(node: AssistStructure.ViewNode, depth: Int) {
            if (node.isAssistBlocked) {
                assistBlocked = true
                return
            }
            if (depth > 60 || pieces.size > 1_500) return
            val t = node.text?.toString()?.trim()
            if (!t.isNullOrEmpty()) {
                pieces += t
            } else {
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { pieces += it }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChildAt(i), depth + 1)
            }
        }
        runCatching {
            for (i in 0 until structure.windowNodeCount) {
                walk(structure.getWindowNodeAt(i).rootViewNode, 0)
            }
        }
        val pkg = runCatching { structure.activityComponent?.packageName }.getOrNull()
        // The trampoline finishes right after showSession, so Android also reports our own now-visible
        // window as the top activity. Ignore those self callbacks or they'd overwrite the real app's
        // package/text with an empty Sovervox snapshot.
        if (pkg == context.packageName) return
        if (app.sovervox.assistant.BuildConfig.DEBUG) {
            android.util.Log.d("SovervoxScreen", "onHandleAssist pkg=$pkg nodes=${pieces.size} blocked=$assistBlocked")
        }
        // Always record the foreground package (even when a game/SurfaceView has 0 text nodes)
        // so sensitive-app denylisting and return-to-caller always know which app is underneath!
        controller.setScreenText(
            text = pieces.distinct().joinToString("\n").takeIf { it.isNotBlank() },
            pkg = pkg,
            secureWindow = assistBlocked,
        )
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        // A screenshot of our own overlay is not useful context; the underlying app's arrived first.
        if (screenshot != null && controller.screenPackageOrNull() == context.packageName) return
        if (app.sovervox.assistant.BuildConfig.DEBUG) {
            android.util.Log.d("SovervoxScreen", "onHandleScreenshot ${screenshot?.width ?: 0}x${screenshot?.height ?: 0}")
        }
        controller.setScreenshot(screenshot)
    }
}
