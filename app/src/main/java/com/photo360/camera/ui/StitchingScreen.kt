package com.photo360.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photo360.camera.stitching.StitchingProgress

@Composable
fun StitchingScreen(
    progress: StitchingProgress,
    errorMessage: String?,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onBackToCapture: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0C0E12)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (errorMessage == null) {
                CircularProgressIndicator(color = Color(0xFF49FF83))
                Text(
                    text = progress.stage,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                LinearProgressIndicator(
                    progress = { (progress.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = Color(0xFF49FF83),
                    trackColor = Color(0x33FFFFFF)
                )
                Text(
                    text = "${progress.percent}% • ${progress.tileCount} tiles",
                    color = Color(0xFF98A2B3),
                    fontSize = 12.sp
                )
            } else {
                Text(
                    text = "Stitching Failed",
                    color = Color(0xFFFF6B6B),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(text = errorMessage, color = Color.White, fontSize = 13.sp)
            }

            if (progress.warnings.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 140.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x33F59E0B))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(progress.warnings) { w ->
                        Text("⚠ $w", color = Color(0xFFFDE68A), fontSize = 12.sp)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (errorMessage == null) {
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                } else {
                    OutlinedButton(onClick = onBackToCapture) { Text("Back to Capture") }
                    Button(onClick = onRetry) { Text("Retry") }
                }
            }
        }
    }
}
