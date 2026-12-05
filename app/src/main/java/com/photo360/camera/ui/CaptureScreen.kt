package com.photo360.camera.ui

import android.hardware.SensorManager
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.photo360.camera.camera.CameraCharacteristicsInfo
import com.photo360.camera.capture.SynchronizedCaptureUiState
import com.photo360.camera.geometry.CaptureTarget
import com.photo360.camera.geometry.OrientationTracker
import com.photo360.camera.sensor.DeviceOrientation
import kotlin.math.abs

@Composable
fun CaptureScreen(
    previewView: PreviewView,
    orientation: DeviceOrientation,
    cameraInfo: CameraCharacteristicsInfo?,
    uiState: SynchronizedCaptureUiState,
    onManualCapture: () -> Unit,
    onTogglePause: () -> Unit,
    onCalibrateZero: () -> Unit,
    onToggleFloor: () -> Unit,
    onRetakeTarget: (Int) -> Unit,
    onReset: () -> Unit,
    onStitch: () -> Unit
) {
    val hFov = cameraInfo?.horizontalFovDeg ?: 60f
    val vFov = cameraInfo?.verticalFovDeg ?: 75f

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        // 360° Spherical Target Projection, Roll Level, Directional Arrow & Hold Ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val pxPerDeg = size.width / hFov

            for (t in uiState.targets) {
                val dYaw = OrientationTracker.angleDiffWrapped(t.yawDeg, orientation.yawDeg.toDouble()).toFloat()
                val dPitch = (t.pitchDeg - orientation.pitchDeg).toFloat()
                if (abs(dYaw) > hFov * 0.9f || abs(dPitch) > vFov * 0.9f) continue

                val x = cx + dYaw * pxPerDeg
                val y = cy - dPitch * pxPerDeg
                val isNext = t.id == uiState.alignedTarget?.id

                drawCircle(
                    color = when {
                        t.isCaptured -> Color(0xCC49FF83)
                        isNext -> Color(0x6649FF83)
                        else -> Color(0x33FFFFFF)
                    },
                    radius = if (t.isCaptured) 13f else 22f,
                    center = Offset(x, y)
                )
                drawCircle(
                    color = if (t.isCaptured || isNext) Color(0xFF49FF83) else Color.White,
                    radius = if (t.isCaptured) 13f else 22f,
                    center = Offset(x, y),
                    style = Stroke(width = 3f)
                )
            }

            // Gyroscope roll horizon line
            rotate(degrees = -orientation.rollDeg, pivot = Offset(cx, cy)) {
                val levelColor = if (abs(orientation.rollDeg) < 4f) Color(0xFF49FF83) else Color(0x99FFFFFF)
                drawLine(levelColor, Offset(cx - 84f, cy), Offset(cx - 48f, cy), strokeWidth = 3f)
                drawLine(levelColor, Offset(cx + 48f, cy), Offset(cx + 84f, cy), strokeWidth = 3f)
            }

            // Directional guidance arrow orbiting center reticle
            if (uiState.arrowVisible && !uiState.isPaused) {
                rotate(degrees = uiState.arrowAngleDeg, pivot = Offset(cx, cy)) {
                    val arrowTipY = cy - 72f
                    val path = Path().apply {
                        moveTo(cx, arrowTipY - 18f)
                        lineTo(cx - 12f, arrowTipY + 4f)
                        lineTo(cx + 12f, arrowTipY + 4f)
                        close()
                    }
                    drawPath(path, color = Color(0xFF49FF83))
                }
            }

            // Center reticle & hold-to-capture progress arc
            val reticleRadius = 42f
            drawCircle(
                color = if (uiState.holdProgress > 0f) Color(0x6649FF83) else Color(0xAAFFFFFF),
                radius = reticleRadius,
                center = Offset(cx, cy),
                style = Stroke(width = 4f)
            )
            if (uiState.holdProgress > 0f) {
                drawArc(
                    color = Color(0xFF49FF83),
                    startAngle = -90f,
                    sweepAngle = uiState.holdProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(cx - reticleRadius, cy - reticleRadius),
                    size = Size(reticleRadius * 2, reticleRadius * 2),
                    style = Stroke(width = 7f, cap = StrokeCap.Round)
                )
            }
        }

        // Top Telemetry & Progress
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val accText = if (orientation.sensorAccuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) " • Low Acc" else ""
                val moveText = if (orientation.isStable) "Steady" else "Moving"
                StatusPill("Y ${orientation.yawDeg.toInt()}° P ${orientation.pitchDeg.toInt()}° • $moveText$accText")
                StatusPill("${uiState.progress.capturedCount} / ${uiState.progress.totalCount}")
            }

            LinearProgressIndicator(
                progress = { uiState.progress.progressFraction },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = Color(0xFF49FF83),
                trackColor = Color(0x44FFFFFF)
            )
        }

        // Error or Floor Guidance Banner
        Column(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 68.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (uiState.lastError != null) {
                StatusPill(uiState.lastError, Color(0xCC991B1B))
            } else if (uiState.progress.allNormalDone && !uiState.inFloorCapture) {
                StatusPill("Tap Floor Mode when ready to capture bottom tile", Color(0xCC1E3A8A))
            }
        }

        // Bottom Controls + Retake Strip
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xAA000000))
                .padding(bottom = 14.dp, top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = onCalibrateZero, modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text("Zero Yaw", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onToggleFloor,
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Text(if (uiState.inFloorCapture) "Floor: ON" else "Floor: OFF", fontSize = 11.sp)
                }
            }

            val captured = uiState.targets.filter { it.isCaptured }
            if (captured.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(captured, key = { it.id }) { target ->
                        RetakeChip(target = target, onClick = { onRetakeTarget(target.id) })
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onTogglePause) {
                        Text(if (uiState.isPaused) "Resume" else "Pause", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onReset) {
                        Text("Reset", fontSize = 12.sp)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.2f))
                        .clickable(enabled = !uiState.isPaused && !uiState.isCapturing, onClick = onManualCapture)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(modifier = Modifier.fillMaxSize().clip(CircleShape).background(Color.White))
                }

                Button(
                    onClick = onStitch,
                    enabled = uiState.progress.capturedCount >= 2 && !uiState.isCapturing,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF49FF83), contentColor = Color(0xFF06140B))
                ) {
                    Text("Stitch", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, containerColor: Color = Color(0xAA0C0E12)) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(containerColor)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun RetakeChip(target: CaptureTarget, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x3349FF83))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text("↻ ${target.ring.wireName}#${target.id}", color = Color(0xFF49FF83), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
