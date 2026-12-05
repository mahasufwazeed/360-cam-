package com.photo360.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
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
import com.photo360.camera.camera.CameraEngine
import com.photo360.camera.camera.CameraFov
import com.photo360.camera.capture.CaptureSessionController
import com.photo360.camera.sensor.SensorFusionEngine
import com.photo360.camera.stitching.OpenCVStitchingEngine
import com.photo360.camera.stitching.StitchResult
import com.photo360.camera.ui.CaptureScreen
import com.photo360.camera.ui.StitchingScreen
import com.photo360.camera.ui.Viewer360Screen
import kotlinx.coroutines.launch
import java.io.File

private enum class AppRoute { CAPTURE, STITCHING, VIEWER }

class MainActivity : ComponentActivity() {

    private lateinit var sensorEngine: SensorFusionEngine
    private lateinit var cameraEngine: CameraEngine
    private lateinit var sessionController: CaptureSessionController
    private val stitchEngine by lazy { OpenCVStitchingEngine() }

    private val hasCameraPermission = mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasCameraPermission.value = granted }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensorEngine = SensorFusionEngine(this)
        cameraEngine = CameraEngine(this)
        sessionController = CaptureSessionController(this, cameraEngine, lifecycleScope)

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
            var cameraFov by remember { mutableStateOf(CameraFov(58f, 74f)) }
            var stitchError by remember { mutableStateOf<String?>(null) }
            var stitchedFile by remember { mutableStateOf<File?>(null) }

            val orientation by sensorEngine.orientation.collectAsState()
            val session by sessionController.state.collectAsState()

            LaunchedEffect(orientation) {
                if (route == AppRoute.CAPTURE) {
                    sessionController.onOrientationUpdate(orientation)
                }
            }

            val previewView = remember {
                PreviewView(this).apply {
                    cameraEngine.start(
                        lifecycleOwner = this@MainActivity,
                        previewView = this,
                        onReady = { fov ->
                            cameraFov = fov
                            sessionController.initializeGrid(fov)
                        },
                        onError = { /* logged in CameraEngine */ }
                    )
                }
            }

            fun runStitch() {
                route = AppRoute.STITCHING
                stitchError = null
                val tiles = session.targets.mapNotNull { it.capturedFile }
                val outFile = File(filesDir, "outputs/pano_${System.currentTimeMillis()}.jpg")
                lifecycleScope.launch {
                    when (val res = stitchEngine.stitch(tiles, outFile)) {
                        is StitchResult.Success -> {
                            stitchedFile = res.outputFile
                            route = AppRoute.VIEWER
                        }
                        is StitchResult.Failure -> {
                            stitchError = res.reason
                        }
                    }
                }
            }

            when (route) {
                AppRoute.CAPTURE -> CaptureScreen(
                    previewView = previewView,
                    orientation = orientation,
                    fov = cameraFov,
                    session = session,
                    onManualCapture = { sessionController.manualCapture(orientation) },
                    onTogglePause = {
                        if (session.isPaused) sessionController.resumeSession()
                        else sessionController.pauseSession()
                    },
                    onRetakeTarget = { sessionController.retakeTarget(it) },
                    onReset = { sessionController.resetSession(cameraFov) },
                    onStitch = { runStitch() }
                )
                AppRoute.STITCHING -> StitchingScreen(
                    tileCount = session.capturedCount,
                    errorMessage = stitchError,
                    onRetry = { runStitch() },
                    onBackToCapture = { route = AppRoute.CAPTURE }
                )
                AppRoute.VIEWER -> stitchedFile?.let { file ->
                    Viewer360Screen(
                        panoramaFile = file,
                        onBack = {
                            sessionController.resetSession(cameraFov)
                            route = AppRoute.CAPTURE
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sensorEngine.start()
    }

    override fun onPause() {
        super.onPause()
        sensorEngine.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraEngine.shutdown()
    }
}
