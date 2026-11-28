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
 *    file, and returns to Voxa with the photo attached.
 */
class TrampolineActivity : ComponentActivity() {
    companion object {
        const val ACTION_UNLOCK_AND_RESUME = "app.voxa.assistant.action.UNLOCK_AND_RESUME"
        const val ACTION_CAPTURE_PHOTO = "app.voxa.assistant.action.CAPTURE_PHOTO"
        private const val STATE_PHOTO_PATH = "state_photo_path"

        fun unlockIntent(ctx: Context): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_UNLOCK_AND_RESUME
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        fun cameraIntent(ctx: Context): Intent =
            Intent(ctx, TrampolineActivity::class.java).apply {
                action = ACTION_CAPTURE_PHOTO
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }

    private var tempPhotoPath: String? = null

    private val cameraPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            VoxaApp.instance.controller.notifyUiError("Camera permission denied — enable Camera for Voxa to take photos.")
            finish()
        }
    }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val path = tempPhotoPath
        tempPhotoPath = null
        val file = path?.let(::File)
        val bmp: Bitmap? = if (result.resultCode == RESULT_OK) {
            val fromFile = file?.takeIf { it.isFile && it.length() > 0L }?.let {
                runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull()
            }
            @Suppress("DEPRECATION")
            fromFile ?: (result.data?.extras?.get("data") as? Bitmap)
        } else {
            null
        }
        file?.delete()

        if (bmp != null) {
            VoxaApp.instance.controller.attachCameraPhoto(bmp)
            val reopened = app.voxa.assistant.voice.VoxaVoiceInteractionService.instance?.showOverlay(
                fromKeyguard = false,
                autoListen = true,
            ) == true
            if (!reopened) {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
        }
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PHOTO_PATH, tempPhotoPath)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tempPhotoPath = savedInstanceState?.getString(STATE_PHOTO_PATH)
        if (savedInstanceState != null) {
            // Activity was recreated while system camera was open — wait for ActivityResult callback!
            return
        }
        when (intent?.action) {
            ACTION_UNLOCK_AND_RESUME -> handleUnlock()
            ACTION_CAPTURE_PHOTO -> handleCamera()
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
