package com.photo360.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun StitchingScreen(
    tileCount: Int,
    errorMessage: String?,
    onRetry: () -> Unit,
    onBackToCapture: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0C0E12)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (errorMessage == null) {
                CircularProgressIndicator(color = Color(0xFF49FF83))
                Text(
                    text = "Stitching $tileCount Spherical Tiles...",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "ORB Feature Matching • Bundle Adjustment • GraphCut Seams • Multi-Band Blending",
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
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onBackToCapture) {
                        Text("Back to Capture")
                    }
                    Button(onClick = onRetry) {
                        Text("Retry Stitch")
                    }
                }
            }
        }
    }
}
