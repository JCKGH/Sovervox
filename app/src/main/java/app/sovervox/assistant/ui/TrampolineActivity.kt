package app.sovervox.assistant.ui

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.sovervox.assistant.SovervoxApp
import app.sovervox.assistant.voice.SovervoxVoiceInteractionService
import java.io.File

/**
 * Transparent trampoline activity for operations that a VoiceInteractionSession cannot perform directly:
 * 1) ACTION_UNLOCK_AND_RESUME: prompts the Android keyguard (biometric/PIN) to unlock the phone, then
 *    re-opens the assistant overlay and seamlessly resumes the blocked prompt right where it left off.
 * 2) ACTION_CAPTURE_PHOTO: requests CAMERA permission if needed, launches GrapheneOS/system camera
 *    with explicit URI read/write grants, decodes the JPEG into RAM, immediately deletes the temp
 *    file, and returns to Sovervox (overlay or main app, matching where the user tapped) with the photo attached.
 * 3) ACTION_PICK_PHOTO: opens Android's privacy-preserving Photo Picker (no storage permission needed!)
 *    so users can attach an existing picture from their gallery and return directly to the overlay or main app.
 */
class TrampolineActivity : ComponentActivity() {
    companion object {
        const val ACTION_UNLOCK_AND_RESUME = "app.sovervox.assistant.action.UNLOCK_AND_RESUME"
        const val ACTION_CAPTURE_PHOTO = "app.sovervox.assistant.action.CAPTURE_PHOTO"
        const val ACTION_PICK_PHOTO = "app.sovervox.assistant.action.PICK_PHOTO"
        const val ACTION_SHOW_SESSION_WITH_CAPTURE = "app.sovervox.assistant.action.SHOW_SESSION_WITH_CAPTURE"
        const val EXTRA_FROM_OVERLAY = "extra_from_overlay"
        const val EXTRA_RETURN_PACKAGE = "extra_return_package"
        const val EXTRA_AUTO_LISTEN = "extra_auto_listen"
        const val EXTRA_PRESERVE_PHOTO = "extra_preserve_photo"
        const val EXTRA_FORCE_VOICE = "extra_force_voice"
        private const val STATE_PHOTO_PATH = "state_photo_path"
        private const val STATE_FROM_OVERLAY = "state_from_overlay"
        private const val STATE_RETURN_PACKAGE = "state_return_package"
        /** Let the restored activity/task settle before the popup re-attaches over it. */
        private const val OVERLAY_RETURN_DELAY_MS = 260L
        /** If the window never gains focus (keyguard, split-screen), still fire the session. */
        private const val FOCUS_FALLBACK_MS = 220L

        fun unlockIntent(ctx: Context): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_UNLOCK_AND_RESUME
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        /**
         * Android 17+ strips `SHOW_WITH_ASSIST` and `SHOW_WITH_SCREENSHOT` (`VIS self trigger not allowed`)
         * when a background service (such as [app.sovervox.assistant.voice.WakeWordService]) calls `showSession`
         * directly unless this app's UID is in the foreground. Launching this zero-animation translucent
         * trampoline activity puts Sovervox's UID in the foreground just long enough for `onResume()` to
         * finish itself and trigger `showSession` cleanly over the underlying app!
         */
        fun showSessionWithCaptureIntent(
            ctx: Context,
            autoListen: Boolean = true,
            preservePhoto: Boolean = false,
            forceVoiceOutput: Boolean = false,
        ): Intent = Intent(ctx, TrampolineActivity::class.java).apply {
            action = ACTION_SHOW_SESSION_WITH_CAPTURE
            putExtra(EXTRA_FROM_OVERLAY, true)
            putExtra(EXTRA_AUTO_LISTEN, autoListen)
            putExtra(EXTRA_PRESERVE_PHOTO, preservePhoto)
            putExtra(EXTRA_FORCE_VOICE, forceVoiceOutput)
            addFlags(launchFlags(fromOverlay = true) or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }

        fun cameraIntent(ctx: Context, fromOverlay: Boolean, returnPackage: String? = null): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_CAPTURE_PHOTO
                putExtra(EXTRA_FROM_OVERLAY, fromOverlay)
                putExtra(EXTRA_RETURN_PACKAGE, returnPackage)
                addFlags(launchFlags(fromOverlay))
            }

        fun pickPhotoIntent(ctx: Context, fromOverlay: Boolean, returnPackage: String? = null): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_PICK_PHOTO
                putExtra(EXTRA_FROM_OVERLAY, fromOverlay)
                putExtra(EXTRA_RETURN_PACKAGE, returnPackage)
                addFlags(launchFlags(fromOverlay))
            }

        /**
         * `taskAffinity=""` keeps this activity out of MainActivity's task. MULTIPLE_TASK makes
         * Android actually build that fresh transient task instead of reusing the caller's, so the
         * app never flashes up behind the camera; `finishAndRemoveTask()` later drops it entirely.
         */
        private fun launchFlags(fromOverlay: Boolean): Int =
            if (fromOverlay) {
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            } else {
                Intent.FLAG_ACTIVITY_NEW_TASK
            }
    }

    private var tempPhotoPath: String? = null
    private var launchedFromOverlay: Boolean = false
    private var returnPackage: String? = null

    /** Leaves no empty task behind when the overlay started us. */
    private fun finishTrampoline() {
        if (launchedFromOverlay) finishAndRemoveTask() else finish()
    }

    private val cameraPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            SovervoxApp.instance.controller.notifyUiError("Camera permission denied — enable Camera for Sovervox to take photos.")
            finishTrampoline()
        }
    }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val path = tempPhotoPath
        tempPhotoPath = null
        val file = path?.let(::File)
        val bmp: Bitmap? = if (result.resultCode == RESULT_OK) {
            val fromFile = file?.takeIf { it.isFile && it.length() > 0L }?.let {
                decodeDownscaledFile(it.absolutePath)
            }
            @Suppress("DEPRECATION")
            fromFile ?: (result.data?.extras?.get("data") as? Bitmap)
        } else {
            null
        }
        file?.delete()

        if (bmp != null) {
            SovervoxApp.instance.controller.attachCameraPhoto(bmp, label = "Camera photo")
        }
        // Cancelled too: still hand control back (overlay back up, or MainActivity) instead of
        // dumping the user on a blank screen.
        returnToCaller(autoListen = bmp != null && launchedFromOverlay)
    }

    private val photoPickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = if (result.resultCode == RESULT_OK) result.data?.data else null
        if (uri != null) {
            val bmp = decodeDownscaledUri(uri)
            if (bmp != null) {
                SovervoxApp.instance.controller.attachCameraPhoto(bmp, label = "Gallery photo")
            } else {
                SovervoxApp.instance.controller.notifyUiError("Could not read the selected image.")
            }
        }
        returnToCaller(autoListen = false)
    }

    private fun returnToCaller(autoListen: Boolean) {
        if (launchedFromOverlay) {
            // Drop this transient task FIRST, then put the app that owned the screen back in front
            // before re-opening the popup, so the user lands exactly where they started (and never
            // on a blank screen or in MainActivity).
            finishAndRemoveTask()
            bringBackPreviousApp()
            val svc = app.sovervox.assistant.voice.SovervoxVoiceInteractionService.instance
            if (svc != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    {
                        svc.showOverlay(
                            fromKeyguard = false,
                            autoListen = autoListen,
                            preservePhoto = true,
                        )
                    },
                    OVERLAY_RETURN_DELAY_MS,
                )
                return
            }
        }
        // Bring MainActivity right back to the front immediately when launched from the full app
        // (or if the overlay service isn't bound).
        finish()
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            },
        )
    }

    /**
     * Best-effort restore of the screen underneath. `REORDER_TO_FRONT` brings an existing task
     * forward without recreating it; if the package is gone, fall back to the home screen.
     */
    private fun bringBackPreviousApp() {
        val pkg = returnPackage?.takeIf { it.isNotBlank() && it != packageName }
        val back = pkg?.let { runCatching { packageManager.getLaunchIntentForPackage(it) }.getOrNull() }
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        back.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        runCatching { startActivity(back) }
    }

    private fun decodeDownscaledFile(path: String, maxDim: Int = 1600): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        opts.inSampleSize = computeSampleSize(opts.outWidth, opts.outHeight, maxDim)
        opts.inJustDecodeBounds = false
        BitmapFactory.decodeFile(path, opts)
    }.getOrNull()

    private fun decodeDownscaledUri(uri: Uri, maxDim: Int = 1600): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        opts.inSampleSize = computeSampleSize(opts.outWidth, opts.outHeight, maxDim)
        opts.inJustDecodeBounds = false
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()

    private fun computeSampleSize(w: Int, h: Int, maxDim: Int): Int {
        var sample = 1
        val longest = maxOf(w, h)
        while (longest / sample > maxDim) sample *= 2
        return sample
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PHOTO_PATH, tempPhotoPath)
        outState.putBoolean(STATE_FROM_OVERLAY, launchedFromOverlay)
        outState.putString(STATE_RETURN_PACKAGE, returnPackage)
    }

    private var captureTriggered = false
    private var firePending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == ACTION_SHOW_SESSION_WITH_CAPTURE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        tempPhotoPath = savedInstanceState?.getString(STATE_PHOTO_PATH)
        launchedFromOverlay = savedInstanceState?.getBoolean(STATE_FROM_OVERLAY)
            ?: intent?.getBooleanExtra(EXTRA_FROM_OVERLAY, false)
            ?: false
        returnPackage = savedInstanceState?.getString(STATE_RETURN_PACKAGE)
            ?: intent?.getStringExtra(EXTRA_RETURN_PACKAGE)
        if (savedInstanceState != null) {
            // Activity was recreated while camera / photo picker was open — wait for ActivityResult callback!
            return
        }
        when (intent?.action) {
            ACTION_UNLOCK_AND_RESUME -> handleUnlock()
            ACTION_CAPTURE_PHOTO -> handleCamera()
            ACTION_PICK_PHOTO -> handlePickPhoto()
            ACTION_SHOW_SESSION_WITH_CAPTURE -> Unit // Handled in onResume once UID is foreground!
            else -> finishTrampoline()
        }
    }

    override fun onResume() {
        super.onResume()
        if (intent?.action != ACTION_SHOW_SESSION_WITH_CAPTURE) return
        if (captureTriggered) {
            finishAndRemoveTask()
            return
        }
        // The window must be *visible* (not merely resumed) before showSession: VoiceInteractionManagerService's
        // `isSelfTriggerAllowed` asks ActivityTaskManagerInternal.isUidForeground, which only sees a window that
        // has been reported visible. onResume alone is too early, so wait for real focus with a timeout fallback.
        firePending = true
        window?.decorView?.postDelayed({ fireIfPending() }, FOCUS_FALLBACK_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) fireIfPending()
    }

    private fun fireIfPending() {
        if (!firePending) return
        firePending = false
        captureTriggered = true
        val autoListen = intent?.getBooleanExtra(EXTRA_AUTO_LISTEN, true) ?: true
        val preservePhoto = intent?.getBooleanExtra(EXTRA_PRESERVE_PHOTO, false) ?: false
        val forceVoice = intent?.getBooleanExtra(EXTRA_FORCE_VOICE, false) ?: false
        SovervoxVoiceInteractionService.instance?.showOverlayDirect(
            fromKeyguard = false,
            autoListen = autoListen,
            preservePhoto = preservePhoto,
            forceVoiceOutput = forceVoice,
        )
        finishAndRemoveTask()
    }

    private fun handleUnlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km == null || !km.isKeyguardLocked) {
            SovervoxApp.instance.controller.onUnlockedResumePending()
            finishTrampoline()
            return
        }
        km.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    SovervoxApp.instance.controller.onUnlockedResumePending()
                    finishTrampoline()
                }

                override fun onDismissCancelled() {
                    finishTrampoline()
                }

                override fun onDismissError() {
                    finishTrampoline()
                }
            },
        )
    }

    private fun handleCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        } else {
            launchCameraCapture()
        }
    }

    private fun handlePickPhoto() {
        runCatching {
            // Use ACTION_GET_CONTENT with image/* so the user's preferred gallery / file manager / cloud provider
            // appears cleanly in the Android chooser (instead of locking them into Android's local-only PhotoPicker).
            val pickIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            photoPickerLauncher.launch(Intent.createChooser(pickIntent, "Choose image"))
        }.onFailure { err ->
            SovervoxApp.instance.controller.notifyUiError("Could not open image picker: ${err.message}")
            finishTrampoline()
        }
    }

    private fun launchCameraCapture() {
        runCatching {
            val dir = File(cacheDir, "sovervox_cam").apply { mkdirs() }
            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            tempPhotoPath = file.absolutePath
            val uri: Uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            // Explicitly grant URI permissions to all camera handlers (required on GrapheneOS Camera)
            val handlers = packageManager.queryIntentActivities(captureIntent, PackageManager.MATCH_DEFAULT_ONLY)
            for (ri in handlers) {
                grantUriPermission(
                    ri.activityInfo.packageName,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            cameraLauncher.launch(captureIntent)
        }.onFailure { err ->
            tempPhotoPath?.let { File(it).delete() }
            SovervoxApp.instance.controller.notifyUiError("Could not open camera: ${err.message}")
            finishTrampoline()
        }
    }
}
