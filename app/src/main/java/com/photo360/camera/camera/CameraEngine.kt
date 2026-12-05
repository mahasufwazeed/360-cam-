package com.photo360.camera.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.atan

data class CameraFov(
    val horizontalDeg: Float,
    val verticalDeg: Float
)

/**
 * Manages CameraX preview, high-quality JPEG capture, dynamic FOV computation
 * from Camera2 intrinsics, and AE/AWB locking across a 360° session.
 */
class CameraEngine(private val context: Context) {

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null

    @OptIn(ExperimentalCamera2Interop::class)
    fun start(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        onReady: (CameraFov) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().apply {
                    surfaceProvider = previewView.surfaceProvider
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .build()
                imageCapture = capture

                provider.unbindAll()
                val bound = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    capture
                )
                camera = bound
                onReady(computeFov(bound))
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start CameraX", t)
                onError(t)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun computeFov(cam: Camera): CameraFov {
        return try {
            val info = Camera2CameraInfo.from(cam.cameraInfo)
            val sensorSize = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val focals = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            if (sensorSize != null && focals != null && focals.isNotEmpty() && focals[0] > 0f) {
                val f = focals[0]
                // Portrait orientation: sensor height corresponds to horizontal preview FOV
                val hFov = Math.toDegrees(2.0 * atan((sensorSize.height / (2.0 * f)))).toFloat()
                val vFov = Math.toDegrees(2.0 * atan((sensorSize.width / (2.0 * f)))).toFloat()
                CameraFov(hFov.coerceIn(35f, 110f), vFov.coerceIn(45f, 120f))
            } else {
                CameraFov(58f, 74f)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Falling back to default FOV estimate", t)
            CameraFov(58f, 74f)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun setAeAwbLock(locked: Boolean) {
        val cam = camera ?: return
        try {
            val control = Camera2CameraControl.from(cam.cameraControl)
            val opts = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
                .build()
            control.setCaptureRequestOptions(opts)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to set AE/AWB lock=$locked", t)
        }
    }

    suspend fun captureToFile(outputFile: File): File = suspendCancellableCoroutine { cont ->
        val capture = imageCapture
        if (capture == null) {
            cont.resumeWithException(IllegalStateException("ImageCapture not initialized"))
            return@suspendCancellableCoroutine
        }
        val opts = ImageCapture.OutputFileOptions.Builder(outputFile).build()
        capture.takePicture(
            opts,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (cont.isActive) cont.resume(outputFile)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (cont.isActive) cont.resumeWithException(exception)
                }
            }
        )
    }

    fun shutdown() {
        cameraProvider?.unbindAll()
    }

    companion object {
        private const val TAG = "CameraEngine"
    }
}
