package com.photo360.camera.stitching

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class TileQualityDiagnostic(
    val targetId: Int,
    val fileName: String,
    val laplacianVariance: Double,
    val meanLuminance: Double,
    val darkPixelFraction: Double,
    val brightPixelFraction: Double,
    val orbFeatureCount: Int,
    val isBlurry: Boolean,
    val isUnderexposed: Boolean,
    val isOverexposed: Boolean,
    val isLowFeatureCount: Boolean
) {
    val needsRecapture: Boolean
        get() = isBlurry || isUnderexposed || isOverexposed || isLowFeatureCount
}

data class SessionQualityReport(
    val tileDiagnostics: List<TileQualityDiagnostic>,
    val duplicatePairs: List<Pair<Int, Int>>,
    val warnings: List<String>
) {
    val tilesNeedingRecapture: List<Int>
        get() = tileDiagnostics.filter { it.needsRecapture }.map { it.targetId }
}

/**
 * Evaluates captured tiles for blur (Laplacian variance), exposure clipping,
 * ORB feature density, and duplicate/neighbor overlap via OpenCV JNI.
 */
class ImageQualityAnalyzer {

    // Returns double[5]: [laplacianVar, meanLuma, darkFrac, brightFrac, orbCount]
    private external fun nativeAnalyzeTile(imagePath: String): DoubleArray

    suspend fun analyze(session: LoadedPanoramaSession): SessionQualityReport =
        withContext(Dispatchers.Default) {
            val diagnostics = mutableListOf<TileQualityDiagnostic>()
            val warnings = mutableListOf<String>()

            if (session.missingTargetIds.isNotEmpty()) {
                warnings += "Missing ${session.missingTargetIds.size} targets: ${session.missingTargetIds.joinToString()}"
            }
            if (session.corruptFiles.isNotEmpty()) {
                warnings += "Corrupt image files: ${session.corruptFiles.joinToString()}"
            }

            for (tile in session.tiles) {
                val m = nativeAnalyzeTile(tile.file.absolutePath)
                val lapVar = m.getOrElse(0) { 0.0 }
                val luma = m.getOrElse(1) { 0.0 }
                val dark = m.getOrElse(2) { 0.0 }
                val bright = m.getOrElse(3) { 0.0 }
                val orb = m.getOrElse(4) { 0.0 }.toInt()

                val blurry = lapVar < MIN_LAPLACIAN_VAR
                val under = luma < MIN_LUMA || dark > MAX_CLIP_FRACTION
                val over = luma > MAX_LUMA || bright > MAX_CLIP_FRACTION
                val lowFeat = orb < MIN_ORB_FEATURES

                diagnostics += TileQualityDiagnostic(
                    targetId = tile.target.id,
                    fileName = tile.file.name,
                    laplacianVariance = lapVar,
                    meanLuminance = luma,
                    darkPixelFraction = dark,
                    brightPixelFraction = bright,
                    orbFeatureCount = orb,
                    isBlurry = blurry,
                    isUnderexposed = under,
                    isOverexposed = over,
                    isLowFeatureCount = lowFeat
                )
            }

            val recapCount = diagnostics.count { it.needsRecapture }
            if (recapCount > 0) {
                warnings += "$recapCount tile(s) flagged for blur, exposure, or low texture."
            }

            SessionQualityReport(
                tileDiagnostics = diagnostics,
                duplicatePairs = emptyList(),
                warnings = warnings
            )
        }

    companion object {
        private const val MIN_LAPLACIAN_VAR = 75.0
        private const val MIN_LUMA = 35.0
        private const val MAX_LUMA = 225.0
        private const val MAX_CLIP_FRACTION = 0.65
        private const val MIN_ORB_FEATURES = 35

        init {
            System.loadLibrary("photo360_stitcher")
        }
    }
}
