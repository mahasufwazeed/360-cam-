package com.photo360.camera.ui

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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.photo360.camera.camera.CameraFov
import com.photo360.camera.capture.CaptureSessionState
import com.photo360.camera.capture.CaptureTarget
import com.photo360.camera.sensor.DeviceOrientation
import kotlin.math.abs

@Composable
fun CaptureScreen(
    previewView: PreviewView,
    orientation: DeviceOrientation,
    fov: CameraFov,
    session: CaptureSessionState,
    onManualCapture: () -> Unit,
    onTogglePause: () -> Unit,
    onRetakeTarget: (String) -> Unit,
    onReset: () -> Unit,
    onStitch: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // 360 Spherical Guidance & Gyroscope Reticle Overlay
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val pxPerDeg = size.width / fov.horizontalDeg

            // Draw projected targets
            for (t in session.targets) {
                val dYaw = ((t.yawDeg - orientation.yawDeg + 540f) % 360f) - 180f
                val dPitch = t.pitchDeg - orientation.pitchDeg
                if (abs(dYaw) > fov.horizontalDeg * 0.85f || abs(dPitch) > fov.verticalDeg * 0.85f) continue

                val x = cx + dYaw * pxPerDeg
                val y = cy - dPitch * pxPerDeg
                val isAligned = t.id == session.alignedTargetId

                drawCircle(
                    color = when {
                        t.isCaptured -> Color(0xCC49FF83)
                        isAligned -> Color(0x6649FF83)
                        else -> Color(0x44FFFFFF)
                    },
                    radius = if (t.isCaptured) 14f else 22f,
                    center = Offset(x, y)
                )
                drawCircle(
                    color = if (t.isCaptured || isAligned) Color(0xFF49FF83) else Color.White,
                    radius = if (t.isCaptured) 14f else 22f,
                    center = Offset(x, y),
                    style = Stroke(width = 3f)
                )
            }

            // Gyroscope roll horizon line
            rotate(degrees = -orientation.rollDeg, pivot = Offset(cx, cy)) {
                drawLine(
                    color = if (abs(orientation.rollDeg) < 4f) Color(0xFF49FF83) else Color(0x88FFFFFF),
                    start = Offset(cx - 80f, cy),
                    end = Offset(cx - 46f, cy),
                    strokeWidth = 3f
                )
                drawLine(
                    color = if (abs(orientation.rollDeg) < 4f) Color(0xFF49FF83) else Color(0x88FFFFFF),
                    start = Offset(cx + 46f, cy),
                    end = Offset(cx + 80f, cy),
                    strokeWidth = 3f
                )
            }

            // Center reticle & hold-to-capture progress arc
            val reticleRadius = 42f
            drawCircle(
                color = if (session.alignedTargetId != null) Color(0x8849FF83) else Color(0xAAFFFFFF),
                radius = reticleRadius,
                center = Offset(cx, cy),
                style = Stroke(width = 4f)
            )
            if (session.holdProgress > 0f) {
                drawArc(
                    color = Color(0xFF49FF83),
                    startAngle = -90f,
                    sweepAngle = session.holdProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(cx - reticleRadius, cy - reticleRadius),
                    size = Size(reticleRadius * 2, reticleRadius * 2),
                    style = Stroke(width = 7f, cap = StrokeCap.Round)
                )
            }
        }

        // Top HUD
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(
                text = "Yaw ${orientation.yawDeg.toInt()}° • Pitch ${orientation.pitchDeg.toInt()}°" +
                    if (orientation.isStable) " • Steady" else " • Hold Steady"
            )
            StatusPill(text = "${session.capturedCount} / ${session.totalCount}")
        }

        // Error or Floor Guidance Banner
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (session.lastError != null) {
                StatusPill(text = session.lastError, containerColor = Color(0xCC991B1B))
            } else if (orientation.pitchDeg < -35f) {
                StatusPill(text = "Step aside slightly and hold flat for floor tiles")
            }
        }

        // Bottom Controls + Captured Tile Retake Strip
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0x99000000))
                .padding(bottom = 16.dp, top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val captured = session.targets.filter { it.isCaptured }
            if (captured.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(captured, key = { it.id }) { target ->
                        RetakeChip(target = target, onClick = { onRetakeTarget(target.id) })
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onTogglePause) {
                        Text(if (session.isPaused) "Resume" else "Pause", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onReset) {
                        Text("Reset", fontSize = 12.sp)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.2f))
                        .clickable(enabled = !session.isPaused && !session.isCapturing, onClick = onManualCapture)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(Color.White)
                    )
                }

                Button(
                    onClick = onStitch,
                    enabled = session.capturedCount >= 2 && !session.isCapturing,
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
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
        Text("↻ ${target.id}", color = Color(0xFF49FF83), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
