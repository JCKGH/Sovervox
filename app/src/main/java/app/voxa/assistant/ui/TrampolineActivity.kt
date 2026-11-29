package app.voxa.assistant.ui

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
import app.voxa.assistant.VoxaApp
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
        const val ACTION_UNLOCK_AND_RESUME = "app.voxa.assistant.action.UNLOCK_AND_RESUME"
        const val ACTION_CAPTURE_PHOTO = "app.voxa.assistant.action.CAPTURE_PHOTO"
        const val ACTION_PICK_PHOTO = "app.voxa.assistant.action.PICK_PHOTO"
        const val EXTRA_FROM_OVERLAY = "extra_from_overlay"
        private const val STATE_PHOTO_PATH = "state_photo_path"
        private const val STATE_FROM_OVERLAY = "state_from_overlay"

        fun unlockIntent(ctx: Context): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_UNLOCK_AND_RESUME
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        fun cameraIntent(ctx: Context, fromOverlay: Boolean): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_CAPTURE_PHOTO
                putExtra(EXTRA_FROM_OVERLAY, fromOverlay)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        fun pickPhotoIntent(ctx: Context, fromOverlay: Boolean): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_PICK_PHOTO
                putExtra(EXTRA_FROM_OVERLAY, fromOverlay)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }

    private var tempPhotoPath: String? = null
    private var launchedFromOverlay: Boolean = false

    private val cameraPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            VoxaApp.instance.controller.notifyUiError("Camera permission denied — enable Camera for Sovervox to take photos.")
            finish()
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
            VoxaApp.instance.controller.attachCameraPhoto(bmp, label = "Camera photo")
            returnToCaller(autoListen = launchedFromOverlay)
        }
        finish()
    }

    private val photoPickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = if (result.resultCode == RESULT_OK) result.data?.data else null
        if (uri != null) {
            val bmp = decodeDownscaledUri(uri)
            if (bmp != null) {
                VoxaApp.instance.controller.attachCameraPhoto(bmp, label = "Gallery photo")
                returnToCaller(autoListen = false)
            } else {
                VoxaApp.instance.controller.notifyUiError("Could not read the selected image.")
            }
        }
        finish()
    }

    private fun returnToCaller(autoListen: Boolean) {
        if (launchedFromOverlay) {
            // Finish TrampolineActivity first so Android returns to whatever app/home screen was
            // underneath, then pop the overlay right back up over that screen with the photo intact!
            val svc = app.voxa.assistant.voice.VoxaVoiceInteractionService.instance
            if (svc != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    {
                        svc.showOverlay(
                            fromKeyguard = false,
                            autoListen = autoListen,
                            preservePhoto = true,
                        )
                    },
                    180L,
                )
                return
            }
        }
        // Bring MainActivity right back to the front immediately when launched from the full app
        // (or if the overlay service isn't bound).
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tempPhotoPath = savedInstanceState?.getString(STATE_PHOTO_PATH)
        launchedFromOverlay = savedInstanceState?.getBoolean(STATE_FROM_OVERLAY)
            ?: intent?.getBooleanExtra(EXTRA_FROM_OVERLAY, false)
            ?: false
        if (savedInstanceState != null) {
            // Activity was recreated while camera / photo picker was open — wait for ActivityResult callback!
            return
        }
        when (intent?.action) {
            ACTION_UNLOCK_AND_RESUME -> handleUnlock()
            ACTION_CAPTURE_PHOTO -> handleCamera()
            ACTION_PICK_PHOTO -> handlePickPhoto()
            else -> finish()
        }
    }

    private fun handleUnlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km == null || !km.isKeyguardLocked) {
            VoxaApp.instance.controller.onUnlockedResumePending()
            finish()
            return
        }
        km.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    VoxaApp.instance.controller.onUnlockedResumePending()
                    finish()
                }

                override fun onDismissCancelled() {
                    finish()
                }

                override fun onDismissError() {
                    finish()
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
            VoxaApp.instance.controller.notifyUiError("Could not open image picker: ${err.message}")
            finish()
        }
    }

    private fun launchCameraCapture() {
        runCatching {
            val dir = File(cacheDir, "voxa_cam").apply { mkdirs() }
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
            VoxaApp.instance.controller.notifyUiError("Could not open camera: ${err.message}")
            finish()
        }
    }
}
