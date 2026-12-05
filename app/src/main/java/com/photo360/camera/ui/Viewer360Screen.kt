package com.photo360.camera.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.photo360.camera.export.ExportResult
import com.photo360.camera.export.PanoramaExportManager
import com.photo360.camera.stitching.PanoramaQualityReport
import kotlinx.coroutines.launch
import java.io.File

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun Viewer360Screen(
    panoramaFile: File,
    qualityReport: PanoramaQualityReport?,
    exportManager: PanoramaExportManager = remember { PanoramaExportManager() },
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isLoading by remember { mutableStateOf(true) }
    var isFullscreen by remember { mutableStateOf(false) }
    var gyroEnabled by remember { mutableStateOf(false) }
    var isExporting by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = true
                    settings.allowUniversalAccessFromFileURLs = true
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onTextureLoaded() {
                            post { isLoading = false }
                        }
                    }, "AndroidBridge")
                    val html = buildViewerHtml("file://${panoramaFile.absolutePath}")
                    loadDataWithBaseURL("file:///", html, "text/html", "UTF-8", null)
                    webViewRef = this
                }
            }
        )

        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color(0xFF49FF83))
            }
        }

        if (!isFullscreen) {
            // Top QA & Control Bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (qualityReport != null) {
                    val color = if (qualityReport.isAcceptable) Color(0xCC065F46) else Color(0xCC991B1B)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(color)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "QA ${qualityReport.overallScore.toInt()}/100" +
                                if (qualityReport.isAcceptable) "" else " • Defects Found",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { webViewRef?.evaluateJavascript("window.__resetView()", null) }) {
                        Text("Reset", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { isFullscreen = true }) {
                        Text("Full", fontSize = 12.sp)
                    }
                }
            }

            // Bottom Export & Share Bar
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xAA0C0E12))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onBack) { Text("New", fontSize = 12.sp) }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        gyroEnabled = !gyroEnabled
                        webViewRef?.evaluateJavascript("window.__setGyro($gyroEnabled)", null)
                    }) {
                        Text(if (gyroEnabled) "Gyro: ON" else "Gyro: OFF", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        enabled = !isExporting,
                        onClick = {
                            isExporting = true
                            scope.launch {
                                val res = exportManager.exportToMediaStore(context, panoramaFile)
                                isExporting = false
                                val msg = when (res) {
                                    is ExportResult.Success -> "Exported ${res.width}x${res.height} in ${res.durationMs}ms"
                                    is ExportResult.Failure -> "Export failed: ${res.reason}"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        }
                    ) {
                        Text(if (isExporting) "Saving..." else "Export", fontSize = 12.sp)
                    }
                    Button(onClick = {
                        val intent = exportManager.createShareIntent(context, panoramaFile)
                        context.startActivity(Intent.createChooser(intent, "Share 360° Panorama"))
                    }) {
                        Text("Share", fontSize = 12.sp)
                    }
                }
            }
        } else {
            OutlinedButton(
                onClick = { isFullscreen = false },
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
            ) {
                Text("Exit Full", fontSize = 12.sp)
            }
        }
    }
}

private fun buildViewerHtml(imageUrl: String): String = """
<!doctype html>
<html>
<head>
  <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"/>
  <style>html,body{margin:0;height:100%;overflow:hidden;background:#000;touch-action:none;}</style>
</head>
<body>
  <script type="module">
    import * as THREE from 'https://unpkg.com/three@0.170.0/build/three.module.js';
    const scene = new THREE.Scene();
    const camera = new THREE.PerspectiveCamera(75, innerWidth / innerHeight, 0.1, 1000);
    const renderer = new THREE.WebGLRenderer({ antialias: true });
    renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
    renderer.setSize(innerWidth, innerHeight);
    document.body.appendChild(renderer.domElement);

    const geo = new THREE.SphereGeometry(500, 64, 40);
    geo.scale(-1, 1, 1);
    const mat = new THREE.MeshBasicMaterial({ color: 0xffffff });
    scene.add(new THREE.Mesh(geo, mat));

    new THREE.TextureLoader().load('$imageUrl', (tex) => {
      tex.colorSpace = THREE.SRGBColorSpace;
      mat.map = tex;
      mat.needsUpdate = true;
      if (window.AndroidBridge) window.AndroidBridge.onTextureLoaded();
    });

    let yaw = 0, pitch = 0, fov = 75, gyro = false;
    let dragging = false, lx = 0, ly = 0, pinchDist = 0;

    window.__resetView = () => { yaw = 0; pitch = 0; fov = 75; camera.fov = 75; camera.updateProjectionMatrix(); };
    window.__setGyro = (enabled) => { gyro = enabled; };

    addEventListener('touchstart', e => {
      if (e.touches.length === 2) {
        dragging = false;
        pinchDist = Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY);
      } else if (e.touches.length === 1) {
        dragging = true; lx = e.touches[0].clientX; ly = e.touches[0].clientY;
      }
    });
    addEventListener('touchmove', e => {
      if (e.touches.length === 2) {
        const d = Math.hypot(e.touches[0].clientX - e.touches[1].clientX, e.touches[0].clientY - e.touches[1].clientY);
        fov = Math.max(30, Math.min(110, fov - (d - pinchDist) * 0.15));
        camera.fov = fov; camera.updateProjectionMatrix();
        pinchDist = d;
      } else if (dragging && e.touches.length === 1) {
        yaw -= (e.touches[0].clientX - lx) * 0.004;
        pitch = Math.max(-1.45, Math.min(1.45, pitch + (e.touches[0].clientY - ly) * 0.004));
        lx = e.touches[0].clientX; ly = e.touches[0].clientY;
      }
    });
    addEventListener('touchend', () => { dragging = false; });
    addEventListener('deviceorientation', e => {
      if (!gyro || e.alpha == null) return;
      yaw = THREE.MathUtils.degToRad(-e.alpha);
      pitch = THREE.MathUtils.clamp(THREE.MathUtils.degToRad((e.beta || 90) - 90), -1.45, 1.45);
    });
    addEventListener('resize', () => { camera.aspect = innerWidth / innerHeight; camera.updateProjectionMatrix(); renderer.setSize(innerWidth, innerHeight); });
    (function loop() {
      requestAnimationFrame(loop);
      camera.lookAt(Math.cos(pitch)*Math.cos(yaw), Math.sin(pitch), Math.cos(pitch)*Math.sin(yaw));
      renderer.render(scene, camera);
    })();
  </script>
</body>
</html>
""".trimIndent()
