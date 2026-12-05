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
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.photo360.camera.geometry.CaptureGeometryEngine
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.atan

data class CameraCharacteristicsInfo(
    val cameraId: String,
    val horizontalFovDeg: Float,
    val verticalFovDeg: Float,
    val effectiveFovDeg: Double,
    val minZoom: Double,
    val aeLockSupported: Boolean,
    val awbLockSupported: Boolean
)

data class CapturedFrameResult(
    val file: File,
    val imageTimestampNs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int
)

/**
 * Manages CameraX initialization, consistent 4:3 rear-lens configuration,
 * Camera2 FOV & lock capability inspection, and timestamp-synchronized JPEG capture.
 */
class CameraController(
    private val context: Context,
    private val geometryEngine: CaptureGeometryEngine = CaptureGeometryEngine()
) {
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var characteristicsInfo: CameraCharacteristicsInfo? = null
    private val captureExecutor = Executors.newSingleThreadExecutor()

    @OptIn(ExperimentalCamera2Interop::class)
    fun initialize(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        onReady: (CameraCharacteristicsInfo) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val resolutionSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()

                val preview = Preview.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .build()
                    .apply { surfaceProvider = previewView.surfaceProvider }

                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(resolutionSelector)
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
                val info = readCharacteristics(bound)
                characteristicsInfo = info
                Log.i(TAG, "Camera initialized: id=${info.cameraId}, effectiveFov=${info.effectiveFovDeg}, aeLock=${info.aeLockSupported}, awbLock=${info.awbLockSupported}")
                onReady(info)
            } catch (t: Throwable) {
                Log.e(TAG, "CameraX initialization failed", t)
                onError(t)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun readCharacteristics(cam: Camera): CameraCharacteristicsInfo {
        val c2Info = Camera2CameraInfo.from(cam.cameraInfo)
        val sensorSize = c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focals = c2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val aeAvail = c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) ?: false
        val awbAvail = c2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) ?: false
        val minZoom = (cam.cameraInfo.zoomState.value?.minZoomRatio ?: 1.0f).toDouble()

        val (hFov, vFov) = if (sensorSize != null && focals != null && focals.isNotEmpty() && focals[0] > 0f) {
            val f = focals[0].toDouble()
            val h = Math.toDegrees(2.0 * atan(sensorSize.height / (2.0 * f))).toFloat().coerceIn(35f, 120f)
            val v = Math.toDegrees(2.0 * atan(sensorSize.width / (2.0 * f))).toFloat().coerceIn(40f, 130f)
            h to v
        } else {
            60f to 75f
        }

        val effectiveFov = geometryEngine.computeEffectiveFovDeg(vFov.toDouble(), minZoom)
        return CameraCharacteristicsInfo(
            cameraId = c2Info.cameraId,
            horizontalFovDeg = hFov,
            verticalFovDeg = vFov,
            effectiveFovDeg = effectiveFov,
            minZoom = minZoom,
            aeLockSupported = aeAvail,
            awbLockSupported = awbAvail
        )
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun setExposureAndWhiteBalanceLock(locked: Boolean) {
        val cam = camera ?: return
        val info = characteristicsInfo ?: return
        if (!info.aeLockSupported && !info.awbLockSupported) return

        try {
            val builder = CaptureRequestOptions.Builder()
            if (info.aeLockSupported) builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
            if (info.awbLockSupported) builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(builder.build())
            Log.i(TAG, "Set AE/AWB lock=$locked")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to update AE/AWB lock=$locked", t)
        }
    }

    /**
     * Captures a JPEG frame in memory via OnImageCapturedCallback so the exact
     * hardware ImageProxy.imageInfo.timestamp is preserved for sensor synchronization.
     */
    suspend fun captureFrame(outputFile: File): CapturedFrameResult =
        suspendCancellableCoroutine { cont ->
            val capture = imageCapture
            if (capture == null) {
                cont.resumeWithException(IllegalStateException("ImageCapture not initialized"))
                return@suspendCancellableCoroutine
            }

            capture.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            val timestampNs = image.imageInfo.timestamp
                            val rotationDeg = image.imageInfo.rotationDegrees
                            val w = image.width
                            val h = image.height

                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            outputFile.parentFile?.mkdirs()
                            outputFile.writeBytes(bytes)

                            if (cont.isActive) {
                                cont.resume(
                                    CapturedFrameResult(
                                        file = outputFile,
                                        imageTimestampNs = timestampNs,
                                        width = w,
                                        height = h,
                                        rotationDegrees = rotationDeg
                                    )
                                )
                            }
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        } finally {
                            image.close()
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        Log.e(TAG, "ImageCapture failed: ${exception.imageCaptureError}", exception)
                        if (cont.isActive) cont.resumeWithException(exception)
                    }
                }
            )
        }

    fun shutdown() {
        cameraProvider?.unbindAll()
        captureExecutor.shutdown()
    }

    companion object {
        private const val TAG = "CameraController"
    }
}
