package app.sovervox.assistant.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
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
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.sovervox.assistant.SovervoxApp

/**
 * Full-screen CameraX viewfinder rendered **inside the assistant overlay window**.
 *
 * Because no activity is started, the app underneath the popup is never backgrounded, never
 * re-created and never replaced by MainActivity: the user taps the shutter and is exactly where
 * they were. (The separate QuickCaptureActivity remains only as a permission/full-app fallback.)
 */
@Composable
fun CameraCaptureLayer(
    onClose: () -> Unit,
    onCaptured: (Bitmap) -> Unit,
) {
    var facing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var capturing by remember { mutableStateOf(false) }
    val captureSlot = remember { arrayOfNulls<ImageCapture>(1) }

    Box(modifier = Modifier.fillMaxSize().background(ComposeColor.Black)) {
        CameraPreview(
            facing = facing,
            onReady = { capture -> captureSlot[0] = capture },
            modifier = Modifier.fillMaxSize(),
        )

        // Close (top end, cutout/status safe).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .statusBarsPadding(),
        ) {
            CameraRoundButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
            ) { Icon(Icons.Default.Close, contentDescription = "Close camera", tint = ComposeColor.White) }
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
            CameraRoundButton(onClick = {
                facing = if (facing == CameraSelector.LENS_FACING_BACK) {
                    CameraSelector.LENS_FACING_FRONT
                } else {
                    CameraSelector.LENS_FACING_BACK
                }
            }) { Icon(Icons.Default.Cameraswitch, contentDescription = "Flip camera", tint = ComposeColor.White) }

            CameraShutter(enabled = !capturing) {
                val capture = captureSlot[0] ?: return@CameraShutter
                capturing = true
                capture.takePicture(
                    ContextCompat.getMainExecutor(SovervoxApp.instance),
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            val bmp = runCatching { image.toDownscaledBitmap() }.getOrNull()
                            image.close()
                            capturing = false
                            if (bmp == null) {
                                SovervoxApp.instance.controller.notifyUiError("Could not process the photo — try again.")
                            } else {
                                onCaptured(bmp)
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            capturing = false
                            SovervoxApp.instance.controller.notifyUiError("Camera capture failed: ${exception.message}")
                        }
                    },
                )
            }

            // Kept as a quick way back out; gallery picking lives in the composer.
            CameraRoundButton(onClick = onClose) {
                Icon(Icons.Default.PhotoCamera, contentDescription = "Close camera", tint = ComposeColor.White)
            }
        }
    }
}

@Composable
private fun CameraPreview(facing: Int, onReady: (ImageCapture) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(ctx).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
    DisposableEffect(facing, lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        val listener = Runnable {
            val provider = runCatching { future.get() }.getOrNull() ?: return@Runnable
            val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG)
                .build()
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.Builder().requireLensFacing(facing).build(),
                    preview,
                    capture,
                )
                onReady(capture)
            }.onFailure { Log.w("SovervoxCamera", "bind failed: ${it.message}") }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(ctx))
        onDispose { runCatching { future.get()?.unbindAll() } }
    }
}

private fun ImageProxy.toDownscaledBitmap(): Bitmap? {
    val buffer = planes[0].buffer
    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    while (longest / sample > 1600) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    val degrees = imageInfo.rotationDegrees
    if (degrees == 0) return decoded
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
}

@Composable
private fun CameraRoundButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(ComposeColor.Black.copy(alpha = 0.45f))
            .border(1.dp, ComposeColor.White.copy(alpha = 0.25f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun CameraShutter(enabled: Boolean, onClick: () -> Unit) {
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
