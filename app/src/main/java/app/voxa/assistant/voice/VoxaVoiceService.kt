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
            @Suppress("DEPRECATION")
            w.navigationBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            w.statusBarColor = android.graphics.Color.TRANSPARENT
            w.isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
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
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        window?.window?.let { w ->
            @Suppress("DEPRECATION")
            w.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
        }
        val preservePhoto = args?.getBoolean("voxa_preserve_photo", false) ?: false
        if (!preservePhoto) {
            controller.clearScreenContext()
        }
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
        window?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller.setIntentLauncher(null)
        controller.stopCurrent()
        // Keep any explicitly attached camera/gallery photo across hide so it survives capture handoff
        controller.clearScreenContext(keepAttachedPhoto = true)
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            lifecycleRegistry.currentState = Lifecycle.State.CREATED
        }
        super.onHide()
    }

    override fun onDestroy() {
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
        if (pieces.isNotEmpty()) {
            controller.setScreenText(pieces.distinct().joinToString("\n"), pkg)
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (screenshot != null) {
            controller.setScreenshot(screenshot)
        }
    }
}
