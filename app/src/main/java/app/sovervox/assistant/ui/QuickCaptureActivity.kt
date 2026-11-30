package app.sovervox.assistant.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.sovervox.assistant.SovervoxApp
import app.sovervox.assistant.voice.SovervoxVoiceInteractionService

/**
 * In-app camera with a single-tap shutter: no review/checkmark screen, no temp files.
 *
 * The capture goes straight from [ImageCapture.takePicture] to an in-RAM bitmap, is attached to the
 * pending assistant turn, and the activity immediately hands control back to the overlay (or the full
 * app). `taskAffinity=""` plus MULTIPLE_TASK keeps it in its own transient task so MainActivity never
 * flashes up behind the overlay, and `finishAndRemoveTask()` drops the task afterwards.
 *
 * All chrome honours display cutouts (Pixel 10 Pro Fold's unfolded camera cutout sits exactly where
 * the close button lives) plus status/navigation bars.
 */
class QuickCaptureActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_FROM_OVERLAY = "extra_from_overlay"
        private const val EXTRA_RETURN_PACKAGE = "extra_return_package"
        private const val RETURN_DELAY_MS = 260L
        private const val MAX_PHOTO_DIM = 1600

        fun intent(ctx: Context, fromOverlay: Boolean, returnPackage: String? = null): Intent =
            Intent(ctx, QuickCaptureActivity::class.java).apply {
                putExtra(EXTRA_FROM_OVERLAY, fromOverlay)
                putExtra(EXTRA_RETURN_PACKAGE, returnPackage)
                // MULTIPLE_TASK actually builds the fresh transient task behind taskAffinity="".
                addFlags(
                    if (fromOverlay) {
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                    } else {
                        Intent.FLAG_ACTIVITY_NEW_TASK
                    },
                )
            }
    }

    private var launchedFromOverlay = false
    private var returnPackage: String? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null

    private val captureExecutor by lazy { ContextCompat.getMainExecutor(this) }

    private var cameraPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            setContent { QuickCaptureRoot() }
        } else {
            SovervoxApp.instance.controller.notifyUiError("Camera permission denied — enable Camera for Sovervox to take photos.")
            closeAndReturn()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The overlay can summon this from the keyguard; without this the viewfinder would open
        // *behind* the lockscreen and swallow every tap.
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        launchedFromOverlay = intent?.getBooleanExtra(EXTRA_FROM_OVERLAY, false) ?: false
        returnPackage = intent?.getStringExtra(EXTRA_RETURN_PACKAGE)

        if (hasCameraPermission()) {
            setContent { QuickCaptureRoot() }
        } else {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Composable
    private fun QuickCaptureRoot() {
        var capturing by remember { mutableStateOf(false) }
        var facing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
        lensFacing = facing

        VoxaTheme {
            Surface(modifier = Modifier.fillMaxSize(), color = ComposeColor.Black) {
                Box(modifier = Modifier.fillMaxSize()) {
                    CameraViewfinder(facing, Modifier.fillMaxSize())

                    // Top bar: cutout-safe so the close button clears the unfolded inner camera.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .displayCutoutPadding()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        RoundIconButton(
                            icon = { Icon(Icons.Default.Close, contentDescription = "Close camera") },
                            onClick = { closeAndReturn() },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .displayCutoutPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 28.dp, vertical = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        RoundIconButton(
                            icon = { Icon(Icons.Default.Cameraswitch, contentDescription = "Flip camera") },
                            onClick = {
                                facing = if (facing == CameraSelector.LENS_FACING_BACK) {
                                    CameraSelector.LENS_FACING_FRONT
                                } else {
                                    CameraSelector.LENS_FACING_BACK
                                }
                            },
                        )
                        ShutterButton(enabled = !capturing, onClick = { capturePhoto { capturing = it } })
                        RoundIconButton(
                            icon = { Icon(Icons.Default.PhotoCamera, contentDescription = "System camera") },
                            onClick = { openSystemCamera() },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun CameraViewfinder(facing: Int, modifier: Modifier) {
        val ctx = this
        val previewView = remember {
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
        }
        AndroidView(factory = { previewView }, modifier = modifier)
        DisposableEffect(facing) {
            bindCamera(previewView, facing)
            onDispose { if (lensFacing == facing) imageCapture = null }
        }
    }

    private fun bindCamera(previewView: PreviewView, facing: Int) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            cameraProvider = provider
            val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG)
                .build()
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.Builder().requireLensFacing(facing).build(),
                    preview,
                    capture,
                )
                imageCapture = capture
            }.onFailure { err ->
                SovervoxApp.instance.controller.notifyUiError("Camera unavailable: ${err.message}")
            }
        }, captureExecutor)
    }

    private fun capturePhoto(setCapturing: (Boolean) -> Unit) {
        val capture = imageCapture ?: return
        setCapturing(true)
        capture.takePicture(captureExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bmp = runCatching { image.toDownscaledBitmap() }.getOrNull()
                image.close()
                if (bmp == null) {
                    setCapturing(false)
                    SovervoxApp.instance.controller.notifyUiError("Could not process the photo — try again.")
                    return
                }
                SovervoxApp.instance.controller.attachCameraPhoto(bmp, label = "Camera photo")
                closeAndReturn()
            }

            override fun onError(exception: ImageCaptureException) {
                setCapturing(false)
                SovervoxApp.instance.controller.notifyUiError("Camera capture failed: ${exception.message}")
            }
        })
    }

    /** Decodes the in-RAM JPEG plane, samples it down to [MAX_PHOTO_DIM] and applies the sensor rotation. */
    private fun ImageProxy.toDownscaledBitmap(): Bitmap? {
        val buffer = planes[0].buffer
        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sample > MAX_PHOTO_DIM) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val degrees = imageInfo.rotationDegrees
        if (degrees == 0) return decoded
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }

    /** Optional fallback to the user's own camera app (keeps its review UI). */
    private fun openSystemCamera() {
        val trampoline = TrampolineActivity.cameraIntent(this, fromOverlay = launchedFromOverlay, returnPackage = returnPackage)
        startActivity(trampoline)
        finishTrampoline()
    }

    /** Leaves no empty task behind when the overlay started us. */
    private fun finishTrampoline() {
        if (launchedFromOverlay) finishAndRemoveTask() else finish()
    }

    /**
     * Hands control straight back: drop this transient task first, then re-open the overlay over
     * whatever was underneath (never MainActivity) with the photo preserved.
     */
    private fun closeAndReturn() {
        if (launchedFromOverlay) {
            finishAndRemoveTask()
            bringBackPreviousApp()
            val svc = SovervoxVoiceInteractionService.instance
            if (svc != null) {
                Handler(Looper.getMainLooper()).postDelayed(
                    {
                        svc.showOverlay(
                            fromKeyguard = false,
                            autoListen = true,
                            preservePhoto = true,
                        )
                    },
                    RETURN_DELAY_MS,
                )
                return
            }
        }
        finish()
        if (!launchedFromOverlay) {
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
    }

    /** Best-effort restore of the app/home screen that was under the popup. */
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
}

@Composable
private fun RoundIconButton(
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(ComposeColor.Black.copy(alpha = 0.45f))
            .border(1.dp, ComposeColor.White.copy(alpha = 0.25f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides ComposeColor.White,
        ) { icon() }
    }
}

@Composable
private fun ShutterButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(76.dp)
            .clip(CircleShape)
            .background(ComposeColor.White.copy(alpha = if (enabled) 0.28f else 0.16f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(ComposeColor.White.copy(alpha = if (enabled) 1f else 0.6f)),
        )
    }
}
