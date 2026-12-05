package com.photo360.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.photo360.camera.camera.CameraCharacteristicsInfo
import com.photo360.camera.camera.CameraController
import com.photo360.camera.capture.SynchronizedCaptureCoordinator
import com.photo360.camera.sensor.SensorFusionEngine
import com.photo360.camera.stitching.OpenCVStitchingEngine
import com.photo360.camera.stitching.PanoramaQualityAnalyzer
import com.photo360.camera.stitching.PanoramaQualityReport
import com.photo360.camera.stitching.StitchResult
import com.photo360.camera.stitching.StitchingProgress
import com.photo360.camera.ui.CaptureScreen
import com.photo360.camera.ui.StitchingScreen
import com.photo360.camera.ui.Viewer360Screen
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

private enum class AppRoute { CAPTURE, STITCHING, VIEWER }

class MainActivity : ComponentActivity() {

    private lateinit var sensorEngine: SensorFusionEngine
    private lateinit var cameraController: CameraController
    private lateinit var coordinator: SynchronizedCaptureCoordinator
    private val stitchEngine by lazy { OpenCVStitchingEngine() }
    private val qualityAnalyzer by lazy { PanoramaQualityAnalyzer() }
    private var stitchJob: Job? = null

    private val hasCameraPermission = mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasCameraPermission.value = granted }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensorEngine = SensorFusionEngine(this)
        cameraController = CameraController(this)
        coordinator = SynchronizedCaptureCoordinator(
            context = this,
            cameraController = cameraController,
            historyBuffer = sensorEngine.historyBuffer,
            scope = lifecycleScope
        )

        hasCameraPermission.value = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCameraPermission.value) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }

        setContent {
            val granted by hasCameraPermission
            if (!granted) {
                Box(
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("Grant Camera Permission")
                    }
                }
                return@setContent
            }

            var route by remember { mutableStateOf(AppRoute.CAPTURE) }
            var cameraInfo by remember { mutableStateOf<CameraCharacteristicsInfo?>(null) }
            var stitchProgress by remember { mutableStateOf(StitchingProgress("Preparing...", 0, 0)) }
            var stitchError by remember { mutableStateOf<String?>(null) }
            var stitchedFile by remember { mutableStateOf<File?>(null) }
            var qualityReport by remember { mutableStateOf<PanoramaQualityReport?>(null) }

            val orientation by sensorEngine.orientation.collectAsState()
            val uiState by coordinator.uiState.collectAsState()

            LaunchedEffect(orientation) {
                if (route == AppRoute.CAPTURE) {
                    coordinator.onOrientationUpdate(orientation)
                }
            }

            val previewView = remember {
                PreviewView(this).apply {
                    cameraController.initialize(
                        lifecycleOwner = this@MainActivity,
                        previewView = this,
                        onReady = { info ->
                            cameraInfo = info
                            coordinator.startNewSession(info)
                        },
                        onError = { /* logged in CameraController */ }
                    )
                }
            }

            fun runStitch() {
                stitchJob?.cancel()
                route = AppRoute.STITCHING
                stitchError = null
                stitchProgress = StitchingProgress("Initializing...", 0, uiState.progress.capturedCount)
                val sessionDir = File(filesDir, "sessions/${uiState.sessionId}")
                val outFile = File(filesDir, "outputs/pano_${System.currentTimeMillis()}.jpg")

                stitchJob = lifecycleScope.launch {
                    when (val res = stitchEngine.stitchSession(
                        sessionDir = sessionDir,
                        outputFile = outFile,
                        frameMetadata = uiState.capturedMetadata,
                        onProgress = { stitchProgress = it }
                    )) {
                        is StitchResult.Success -> {
                            stitchProgress = stitchProgress.copy(stage = "Validating Panorama Quality", percent = 96)
                            qualityReport = qualityAnalyzer.analyze(res.report.outputFile)
                            stitchedFile = res.report.outputFile
                            route = AppRoute.VIEWER
                        }
                        is StitchResult.Failure -> {
                            stitchError = res.reason
                            stitchProgress = stitchProgress.copy(warnings = res.warnings)
                        }
                    }
                }
            }

            when (route) {
                AppRoute.CAPTURE -> CaptureScreen(
                    previewView = previewView,
                    orientation = orientation,
                    cameraInfo = cameraInfo,
                    uiState = uiState,
                    onManualCapture = { coordinator.manualCapture(orientation) },
                    onTogglePause = {
                        if (uiState.isPaused) coordinator.resume() else coordinator.pause()
                    },
                    onCalibrateZero = { sensorEngine.calibrateZeroYaw() },
                    onToggleFloor = { coordinator.setFloorCaptureEnabled(!uiState.inFloorCapture) },
                    onRetakeTarget = { coordinator.retakeTarget(it) },
                    onReset = { cameraInfo?.let { coordinator.startNewSession(it) } },
                    onStitch = { runStitch() }
                )
                AppRoute.STITCHING -> StitchingScreen(
                    progress = stitchProgress,
                    errorMessage = stitchError,
                    onCancel = {
                        stitchJob?.cancel()
                        route = AppRoute.CAPTURE
                    },
                    onRetry = { runStitch() },
                    onBackToCapture = { route = AppRoute.CAPTURE }
                )
                AppRoute.VIEWER -> stitchedFile?.let { file ->
                    Viewer360Screen(
                        panoramaFile = file,
                        qualityReport = qualityReport,
                        onBack = {
                            cameraInfo?.let { coordinator.startNewSession(it) }
                            route = AppRoute.CAPTURE
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val rot = display?.rotation ?: Surface.ROTATION_0
        sensorEngine.setDisplayRotation(rot)
        sensorEngine.start()
    }

    override fun onPause() {
        super.onPause()
        sensorEngine.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        stitchJob?.cancel()
        cameraController.shutdown()
    }
}
