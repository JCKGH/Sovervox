package app.voxa.assistant.voice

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
import app.voxa.assistant.VoxaApp
import app.voxa.assistant.ui.AssistantOverlaySheet
import app.voxa.assistant.ui.MainActivity
import app.voxa.assistant.ui.VoxaTheme

/**
 * System-bound Default Digital Assistant service.
 * Invoked via corner swipe, long-press power button, lock screen voice trigger, or headset trigger.
 */
class VoxaVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        instance = this
        // Ensure wake-word service starts automatically whenever Android binds Voxa as Default Assistant
        val cfg = app.voxa.assistant.config.ConfigStore.load(applicationContext)
        if (cfg.wakeWordEnabled && !WakeWordService.running.value) {
            WakeWordService.start(applicationContext)
        }
    }

    override fun onShutdown() {
        instance = null
        super.onShutdown()
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        showOverlay(fromKeyguard = true, autoListen = true)
    }

    fun showOverlay(
        fromKeyguard: Boolean = false,
        autoListen: Boolean = true,
        preservePhoto: Boolean = false,
    ): Boolean = runCatching {
        val args = Bundle().apply {
            putBoolean("voxa_keyguard", fromKeyguard)
            putBoolean("voxa_auto_listen", autoListen)
            putBoolean("voxa_preserve_photo", preservePhoto)
        }
        showSession(
            args,
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT,
        )
        true
    }.getOrDefault(false)

    companion object {
        @Volatile
        var instance: VoxaVoiceInteractionService? = null

        /** True while any assistant sheet window is on screen; the wake listener stays paused then. */
        @Volatile
        var sessionVisible: Boolean = false
    }
}

class VoxaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = VoxaSession(this)
}

/**
 * Floating assistant overlay session receiving Android's AssistStructure text and Screenshot bitmap.
 * Mirrors Robot's proven VoiceInteractionSession + Compose LifecycleOwner wiring.
 */
class VoxaSession(ctx: Context) : VoiceInteractionSession(ctx), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val controller get() = VoxaApp.instance.controller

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
            // Also strip every inset type from the layout params: the session framework fits the
            // nav bar again when it adds the window, which leaves a system scrim strip at the bottom.
            runCatching { w.attributes = w.attributes.apply { fitInsetsTypes = 0 } }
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
                // The framework re-applies its own navigation-bar styling when the session window
                // is added, leaving a dark scrim strip over the sheet's bottom edge. Re-assert.
                @Suppress("DEPRECATION")
                w.navigationBarColor = android.graphics.Color.TRANSPARENT
                w.isNavigationBarContrastEnforced = false
            }
            w.decorView.setViewTreeLifecycleOwner(this)
            w.decorView.setViewTreeSavedStateRegistryOwner(this)
        }
        return ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@VoxaSession)
            setViewTreeSavedStateRegistryOwner(this@VoxaSession)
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
                                this@VoxaSession.context
                                    .getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
                            }.getOrDefault(false)
                            runCatching {
                                this@VoxaSession.context.startActivity(
                                    Intent(this@VoxaSession.context, MainActivity::class.java).apply {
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
        VoxaVoiceInteractionService.sessionVisible = true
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
        val preservePhoto = args?.getBoolean("voxa_preserve_photo", false) ?: false
        if (!preservePhoto) {
            controller.clearScreenContext()
        }
        // Both assistant screen-reading switches default to OFF on GrapheneOS; surface that here so
        // the popup can explain and link to the settings instead of silently failing to see anything.
        controller.refreshScreenAccessState()
        controller.refreshVoiceOutputState()
        val autoListen = args?.getBoolean("voxa_auto_listen", true) ?: true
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
        VoxaVoiceInteractionService.sessionVisible = false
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
        VoxaVoiceInteractionService.sessionVisible = false
        controller.clearScreenContext()
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    override fun onHandleAssist(state: AssistState) {
        val structure = state.assistStructure ?: return
        val pieces = ArrayList<String>()
        fun walk(node: AssistStructure.ViewNode, depth: Int) {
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
        android.util.Log.d("VoxaScreen", "onHandleAssist pkg=$pkg nodes=${pieces.size}")
        if (pieces.isNotEmpty()) {
            controller.setScreenText(pieces.distinct().joinToString("\n"), pkg)
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        android.util.Log.d("VoxaScreen", "onHandleScreenshot ${screenshot?.width ?: 0}x${screenshot?.height ?: 0}")
        if (screenshot != null) {
            controller.setScreenshot(screenshot)
        }
    }
}
