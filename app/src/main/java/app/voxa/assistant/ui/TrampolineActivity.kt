package app.voxa.assistant.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import app.voxa.assistant.VoxaApp
import java.io.File

/**
 * Transparent trampoline activity for operations that a VoiceInteractionSession cannot perform directly:
 * 1) ACTION_UNLOCK_AND_RESUME: prompts the Android keyguard (biometric/PIN) to unlock the phone, then
 *    re-opens the assistant overlay and seamlessly resumes the blocked prompt right where it left off.
 * 2) ACTION_CAPTURE_PHOTO: launches the system camera (GrapheneOS Camera) and returns the JPEG to
 *    AssistantController in RAM only (temp file deleted immediately after decode).
 */
class TrampolineActivity : ComponentActivity() {
    companion object {
        const val ACTION_UNLOCK_AND_RESUME = "app.voxa.assistant.action.UNLOCK_AND_RESUME"
        const val ACTION_CAPTURE_PHOTO = "app.voxa.assistant.action.CAPTURE_PHOTO"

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

    private var tempPhotoFile: File? = null

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = tempPhotoFile
        tempPhotoFile = null
        if (success && file != null && file.isFile) {
            val bmp: Bitmap? = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            file.delete()
            if (bmp != null) {
                VoxaApp.instance.controller.attachCameraPhoto(bmp)
                // Re-open the assistant overlay or main activity so the user can ask about the photo
                val reopened = app.voxa.assistant.voice.VoxaVoiceInteractionService.instance?.showOverlay(
                    fromKeyguard = false,
                    autoListen = true,
                ) == true
                if (!reopened) {
                    startActivity(
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    )
                }
            }
        } else {
            file?.delete()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        val dir = File(cacheDir, "voxa_cam").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        tempPhotoFile = file
        val uri: Uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        runCatching { cameraLauncher.launch(uri) }.onFailure {
            file.delete()
            finish()
        }
    }
}
